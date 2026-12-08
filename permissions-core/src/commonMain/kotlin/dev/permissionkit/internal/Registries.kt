package dev.permissionkit

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** Holds the latest known state. Written ONLY by [PermissionReconciliationEngine] while holding its mutex. */
internal class PermissionStateRegistry {
    private val _states = MutableStateFlow<Map<Permission, PermissionResult>>(emptyMap())
    val states: StateFlow<Map<Permission, PermissionResult>> = _states.asStateFlow()
    fun snapshot(): Map<Permission, PermissionResult> = _states.value
    fun replace(new: Map<Permission, PermissionResult>) { _states.value = new }
}

internal class GroupChange(val name: String, val previous: GroupState, val current: GroupState)

internal class PermissionGroupRegistry {
    private val _groups = MutableStateFlow<Map<String, PermissionGroup>>(emptyMap())
    private val _states = MutableStateFlow<Map<String, GroupState>>(emptyMap())
    val states: StateFlow<Map<String, GroupState>> = _states.asStateFlow()

    fun put(group: PermissionGroup) { _groups.value = _groups.value + (group.name to group) }
    fun remove(name: String) {
        _groups.value = _groups.value - name
        _states.value = _states.value - name
    }
    fun referencedPermissions(): Set<Permission> = _groups.value.values.flatMapTo(HashSet()) { it.all }

    /** Re-evaluates every group. Returns only genuine transitions (group existed before and its state differs). */
    fun recompute(permissionStates: Map<Permission, PermissionResult>): List<GroupChange> {
        val old = _states.value
        val new = _groups.value.mapValues { (_, g) -> evaluateGroup(g, permissionStates) }
        _states.value = new
        return new.mapNotNull { (name, cur) ->
            val prev = old[name]
            if (prev != null && prev != cur) GroupChange(name, prev, cur) else null
        }
    }
    fun group(name: String): PermissionGroup? = _groups.value[name]
}

/**
 * replay = 0, extraBufferCapacity = N, DROP_OLDEST: emission never suspends the engine; a collector that falls more
 * than N events behind loses its OLDEST undelivered events. States in [PermissionStateRegistry] are the recovery path.
 */
internal class PermissionEventDispatcher(bufferCapacity: Int) {
    private val flow = MutableSharedFlow<PermissionEvent>(
        replay = 0,
        extraBufferCapacity = bufferCapacity.coerceAtLeast(1),
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<PermissionEvent> = flow.asSharedFlow()
    fun emit(event: PermissionEvent) { flow.tryEmit(event) }
}
