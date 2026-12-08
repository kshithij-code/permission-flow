package dev.permissionkit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Request queue.
 *  - ONE worker coroutine drains a FIFO channel => native prompts are strictly serialized.
 *  - `pending` maps a permission to the request currently queued/running for it => duplicate requests JOIN it.
 *  - Caller cancellation: queued + no other waiter => skipped; in flight => native prompt can't be dismissed,
 *    the operation finishes and state still reconciles, but RequestCompleted is suppressed.
 */
internal class PermissionRequestCoordinator(
    private val scope: CoroutineScope,
    private val delegate: PlatformPermissionDelegate,
    private val engine: PermissionReconciliationEngine,
    private val registry: PermissionStateRegistry,
    private val events: PermissionEventDispatcher,
    private val dependencies: Map<Permission, List<Dependency>>,
    private val clock: () -> Long,
) {
    private class QueuedRequest(val id: String, val permissions: Set<Permission>) {
        val waiters = MutableStateFlow(0)
        val started = MutableStateFlow(false)
        val abandoned = MutableStateFlow(false)
        val deferreds: Map<Permission, CompletableDeferred<PermissionRequestResult>> =
            permissions.associateWith { CompletableDeferred() }
    }

    private val lock = Mutex()
    private val pending = HashMap<Permission, QueuedRequest>() // guarded by lock
    private val queue = Channel<QueuedRequest>(Channel.UNLIMITED)
    private var counter = 0L // guarded by lock
    private val closed = MutableStateFlow(false)

    /** True while a native prompt may be on screen. The manager defers lifecycle/native reconciles meanwhile. */
    val nativeRequestInFlight = MutableStateFlow(false)
    val reconcileDeferred = MutableStateFlow(false)

    init {
        scope.launch {
            try {
                for (qr in queue) process(qr)
            } finally {
                withContext(NonCancellable) {
                    closed.value = true
                    queue.close()
                    while (true) {
                        val r = queue.tryReceive().getOrNull() ?: break
                        failRemaining(r, RequestOutcome.Cancelled, PermissionError(PermissionErrorKind.ManagerClosed, "Manager closed"))
                    }
                }
            }
        }
    }

    suspend fun request(requested: Set<Permission>, onlyMissing: Boolean): PermissionBatchResult {
        if (requested.isEmpty()) return PermissionBatchResult("req-empty", emptyMap())
        engine.register(requested, emptyList())
        val expanded = RequestPlanner.expand(requested, registry.snapshot(), dependencies)
        if (expanded.size != requested.size) engine.register(expanded, emptyList())

        val immediate = LinkedHashMap<Permission, PermissionRequestResult>()
        val awaiting = LinkedHashMap<Permission, Deferred<PermissionRequestResult>>()
        val joined = LinkedHashSet<QueuedRequest>()
        var created: QueuedRequest? = null
        val callId: String

        lock.withLock {
            callId = "req-${++counter}"
            if (closed.value) return closedResult(callId, requested)
            val states = registry.snapshot()
            val toRun = LinkedHashSet<Permission>()
            for (p in expanded) {
                val asked = p in requested
                val st = states[p] ?: PermissionResult.NotDetermined
                val running = pending[p]
                when {
                    st == PermissionResult.Unsupported ->
                        if (asked) immediate[p] = PermissionRequestResult(callId, p, st, RequestOutcome.Unsupported,
                            PermissionError(PermissionErrorKind.Unsupported, "$p is not supported on this platform"))
                    running != null -> { joined += running; if (asked) awaiting[p] = running.deferreds.getValue(p) }
                    (if (onlyMissing) st.hasAccess else st == PermissionResult.Granted) ->
                        if (asked) immediate[p] = PermissionRequestResult(callId, p, st, RequestOutcome.AlreadyGranted)
                    else -> toRun += p
                }
            }
            if (toRun.isNotEmpty()) {
                val qr = QueuedRequest(callId, toRun)
                qr.waiters.value = 1
                toRun.forEach { pending[it] = qr }
                if (queue.trySend(qr).isFailure) {
                    toRun.forEach { pending.remove(it) }
                    return closedResult(callId, requested)
                }
                created = qr
                toRun.filter { it in requested }.forEach { awaiting[it] = qr.deferreds.getValue(it) }
            }
            joined.forEach { it.waiters.update { n -> n + 1 } }
        }

        try {
            for ((p, d) in awaiting) immediate[p] = d.await()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { release(listOfNotNull(created) + joined) }
            throw e
        }
        return PermissionBatchResult(callId, requested.associateWith { immediate.getValue(it) })
    }

    private fun closedResult(callId: String, requested: Set<Permission>) = PermissionBatchResult(callId, requested.associateWith {
        PermissionRequestResult(callId, it, registry.snapshot()[it] ?: PermissionResult.NotDetermined, RequestOutcome.Failed,
            PermissionError(PermissionErrorKind.ManagerClosed, "Manager closed"))
    })

    private fun release(requests: List<QueuedRequest>) {
        for (qr in requests) {
            if (qr.waiters.updateAndGet { it - 1 } <= 0) {
                val inFlight = qr.started.value
                if (inFlight) qr.abandoned.value = true
                events.emit(PermissionRequestCancelled(qr.id, qr.permissions, inFlight, clock()))
            }
        }
    }

    private suspend fun process(qr: QueuedRequest) {
        qr.started.value = true
        if (qr.waiters.value <= 0) {
            failRemaining(qr, RequestOutcome.Cancelled, null)
            return
        }
        nativeRequestInFlight.value = true
        events.emit(PermissionRequestStarted(qr.id, qr.permissions, clock()))
        val finished = LinkedHashMap<Permission, PermissionRequestResult>()
        try {
            for (stage in RequestPlanner.stages(qr.permissions, dependencies)) {
                val states = registry.snapshot()
                val (ready, blocked) = stage.partition { RequestPlanner.dependenciesSatisfied(it, states, dependencies) }
                for (p in blocked) complete(qr, finished, PermissionRequestResult(
                    qr.id, p, states[p] ?: PermissionResult.NotDetermined, RequestOutcome.DependencyNotSatisfied,
                    PermissionError(PermissionErrorKind.DependencyNotSatisfied, "A prerequisite of $p was not granted")))

                val runnable = LinkedHashSet<Permission>()
                for (p in ready) {
                    val st = states[p] ?: PermissionResult.NotDetermined
                    val cfg = delegate.configurationError(p)
                    when {
                        st == PermissionResult.Unsupported -> complete(qr, finished, PermissionRequestResult(qr.id, p, st, RequestOutcome.Unsupported,
                            PermissionError(PermissionErrorKind.Unsupported, "$p is not supported on this platform")))
                        cfg != null -> {
                            engine.reportConfigurationError(p, cfg)
                            complete(qr, finished, PermissionRequestResult(qr.id, p, st, RequestOutcome.Failed, cfg))
                        }
                        st == PermissionResult.Granted -> complete(qr, finished, PermissionRequestResult(qr.id, p, st, RequestOutcome.AlreadyGranted))
                        else -> runnable += p
                    }
                }
                if (runnable.isEmpty()) continue
                for (batch in delegate.partition(runnable)) {
                    val observed = delegate.request(batch)
                    engine.reconcile(observed, ChangeCause.Request, qr.id)
                    val after = registry.snapshot()
                    for (p in batch) complete(qr, finished, PermissionRequestResult(
                        qr.id, p, after[p] ?: observed[p] ?: PermissionResult.NotDetermined, RequestOutcome.Completed))
                }
            }
            if (!qr.abandoned.value) events.emit(PermissionRequestCompleted(qr.id, finished.mapValues { it.value.state }, clock()))
        } catch (e: CancellationException) {
            withContext(NonCancellable) { failRemaining(qr, RequestOutcome.Cancelled, PermissionError(PermissionErrorKind.ManagerClosed, "Manager closed")) }
            throw e
        } catch (t: Throwable) {
            val err = (t as? PermissionPlatformException)?.error
                ?: PermissionError(PermissionErrorKind.PlatformFailure, t.message ?: "Permission request failed", t)
            events.emit(PermissionRequestFailed(qr.id, qr.permissions, err, clock()))
            failRemaining(qr, RequestOutcome.Failed, err)
        } finally {
            nativeRequestInFlight.value = false
            if (reconcileDeferred.getAndUpdate { false } && scope.isActive) engine.reconcileAll(ChangeCause.AppForeground)
        }
    }

    private suspend fun complete(qr: QueuedRequest, finished: MutableMap<Permission, PermissionRequestResult>, r: PermissionRequestResult) {
        finished[r.permission] = r
        lock.withLock { if (pending[r.permission] === qr) pending.remove(r.permission) }
        qr.deferreds.getValue(r.permission).complete(r)
    }

    private suspend fun failRemaining(qr: QueuedRequest, outcome: RequestOutcome, error: PermissionError?) {
        for ((p, d) in qr.deferreds) {
            if (d.isCompleted) continue
            lock.withLock { if (pending[p] === qr) pending.remove(p) }
            d.complete(PermissionRequestResult(qr.id, p, registry.snapshot()[p] ?: PermissionResult.NotDetermined, outcome, error))
        }
    }

}
