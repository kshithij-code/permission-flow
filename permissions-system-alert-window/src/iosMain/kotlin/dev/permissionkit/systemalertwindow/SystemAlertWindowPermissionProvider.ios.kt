package dev.permissionkit.systemalertwindow

import dev.permissionkit.Permission
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult

actual class SystemAlertWindowPermissionProvider actual constructor() : PermissionProvider {
    override val supportedPermissions: Set<Permission> = emptySet()

    override suspend fun status(permission: Permission): PermissionResult = PermissionResult.Unsupported

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> =
        batch.associateWith { PermissionResult.Unsupported }
}