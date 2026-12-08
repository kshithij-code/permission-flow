package dev.permissionkit.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.permissionkit.GroupState
import dev.permissionkit.Permission
import dev.permissionkit.PermissionEvent
import dev.permissionkit.PermissionManager
import dev.permissionkit.PermissionResult
import kotlinx.coroutines.flow.Flow

/** Returns the manager's event stream, remembered for [manager]. Collect it from a coroutine or use [PermissionEventEffect]. */
@Composable
fun rememberPermissionEvents(manager: PermissionManager): Flow<PermissionEvent> = remember(manager) { manager.events }

/** Collects manager events while this composable is in the composition; the latest [onEvent] callback is always used. */
@Composable
fun PermissionEventEffect(manager: PermissionManager, onEvent: (PermissionEvent) -> Unit) {
    val current by rememberUpdatedState(onEvent)
    LaunchedEffect(manager) { manager.events.collect { current(it) } }
}

/** Collects all currently registered permission states as Compose state. */
@Composable
fun rememberPermissionStates(manager: PermissionManager): State<Map<Permission, PermissionResult>> =
    manager.states.collectAsState()

/** Collects one permission's known state; the value is null until the permission has been registered or requested. */
@Composable
fun rememberPermissionState(manager: PermissionManager, permission: Permission): State<PermissionResult?> =
    remember(manager, permission) { manager.observe(permission) }.collectAsState(initial = manager.states.value[permission])

/** Collects one registered group's aggregate state; the value is null until the group has been registered. */
@Composable
fun rememberGroupState(manager: PermissionManager, groupName: String): State<GroupState?> =
    remember(manager, groupName) { manager.observeGroup(groupName) }.collectAsState(initial = manager.groupStates.value[groupName])
