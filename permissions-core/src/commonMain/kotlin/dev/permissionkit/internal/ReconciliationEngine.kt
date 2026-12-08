package dev.permissionkit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * THE single place where permission state changes. Every source (initial read, request result, foreground,
 * native callback, manual) funnels through [applyLocked] under one mutex, so transitions are computed against a
 * consistent "before" and each transition is emitted exactly once.
 *
 * Order inside a change: 1) registry updated, 2) events emitted. A collector that sees an event can therefore
 * always read a [PermissionStateRegistry] at least as new as the event.
 */
internal class PermissionReconciliationEngine(
    private val delegate: PlatformPermissionDelegate,
    private val registry: PermissionStateRegistry,
    private val groups: PermissionGroupRegistry,
    private val events: PermissionEventDispatcher,
    private val clock: () -> Long,
) {
    private val mutex = Mutex()
    private val revoked = HashSet<Permission>() // guarded by mutex

    suspend fun register(permissions: Set<Permission>, newGroups: List<PermissionGroup>) = mutex.withLock {
        val wanted = permissions + newGroups.flatMap { it.all }
        val before = registry.snapshot()
        val fresh = wanted.filter { it !in before }
        val fetched = fresh.associateWith { safeStatus(it) }
        fresh.forEach { p -> delegate.configurationError(p)?.let { reportConfigurationError(p, it) } }
        val after = before + fetched
        registry.replace(after)
        newGroups.forEach { groups.put(it) }
        groups.recompute(after) // silent: a new group has no previous state
        if (fresh.isNotEmpty() || newGroups.isNotEmpty()) {
            events.emit(InitialSnapshot(after, fresh.toSet(), groups.states.value, clock()))
        }
    }

    suspend fun unregister(permissions: Set<Permission>) = mutex.withLock {
        val removable = permissions - groups.referencedPermissions()
        registry.replace(registry.snapshot() - removable)
        revoked.removeAll(removable)
    }

    suspend fun unregisterGroup(name: String) = mutex.withLock { groups.remove(name) }

    suspend fun reconcileAll(cause: ChangeCause) = mutex.withLock {
        val observed = registry.snapshot().keys.associateWith { safeStatus(it) }
        applyLocked(observed, cause, null)
    }

    suspend fun reconcileOnly(permissions: Set<Permission>, cause: ChangeCause) = mutex.withLock {
        val known = registry.snapshot().keys
        val observed = permissions.filter { it in known }.associateWith { safeStatus(it) }
        applyLocked(observed, cause, null)
    }

    /** Applies states returned by a native request. */
    suspend fun reconcile(observed: Map<Permission, PermissionResult>, cause: ChangeCause, requestId: String?) =
        mutex.withLock { applyLocked(observed, cause, requestId) }

    fun reportConfigurationError(permission: Permission?, error: PermissionError) {
        events.emit(PermissionConfigurationError(permission, error, clock()))
    }

    private suspend fun safeStatus(p: Permission): PermissionResult = try {
        delegate.status(p)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        reportConfigurationError(p, PermissionError(PermissionErrorKind.PlatformFailure, "status($p) failed: ${t.message}", t))
        registry.snapshot()[p] ?: PermissionResult.NotDetermined
    }

    private fun applyLocked(observed: Map<Permission, PermissionResult>, cause: ChangeCause, requestId: String?) {
        val before = registry.snapshot()
        val after = before.toMutableMap()
        val out = ArrayList<PermissionEvent>()
        for ((p, new) in observed) {
            val prev = before[p] ?: continue
            if (prev == new) continue
            after[p] = new
            out += classify(p, prev, new, cause, requestId)
        }
        if (after == before) return
        registry.replace(after)
        out.forEach(events::emit)
        for (c in groups.recompute(after)) events.emit(groupEvent(c, after))
    }

    private fun classify(p: Permission, prev: PermissionResult, cur: PermissionResult, cause: ChangeCause, rid: String?): PermissionEvent {
        val t = clock()
        return when {
            cur == PermissionResult.Limited -> PermissionLimited(p, prev, cur, cause, rid, t)
            cur == PermissionResult.Granted ->
                if (revoked.remove(p)) PermissionRestored(p, prev, cur, cause, rid, t) else PermissionGranted(p, prev, cur, cause, rid, t)
            prev.hasAccess && !cur.hasAccess && cur != PermissionResult.Unsupported -> {
                revoked += p
                PermissionRevoked(p, prev, cur, cause, rid, t)
            }
            cur == PermissionResult.Denied -> PermissionDenied(p, prev, cur, cause, rid, t)
            cur == PermissionResult.PermanentlyDenied -> PermissionPermanentlyDenied(p, prev, cur, cause, rid, t)
            else -> PermissionStatusChanged(p, prev, cur, cause, rid, t)
        }
    }

    private fun groupEvent(c: GroupChange, states: Map<Permission, PermissionResult>): PermissionGroupEvent {
        val members = groups.group(c.name)?.all.orEmpty().associateWith { states[it] ?: PermissionResult.NotDetermined }
        val t = clock()
        return when (c.current.status) {
            GroupStatus.FullyGranted -> GroupFullyGranted(c.name, c.previous, c.current, members, t)
            GroupStatus.PartiallyGranted -> GroupPartiallyGranted(c.name, c.previous, c.current, members, t)
            GroupStatus.Denied -> GroupDenied(c.name, c.previous, c.current, members, t)
            GroupStatus.Undetermined -> GroupStatusChanged(c.name, c.previous, c.current, members, t)
        }
    }
}
