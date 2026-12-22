package dev.permissionkit.motion

import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreMotion.*
import platform.Foundation.NSBundle
import platform.Foundation.NSDate
import platform.Foundation.NSOperationQueue
import kotlin.coroutines.resume

actual class MotionPermissionProvider actual constructor() : PermissionProvider {
    private val manager = CMMotionActivityManager()

    override val supportedPermissions: Set<Permission> = setOf(Permission.Motion)

    override fun configurationError(permission: Permission): PermissionError? =
        if (NSBundle.mainBundle.objectForInfoDictionaryKey("NSMotionUsageDescription") == null) {
            PermissionError(PermissionErrorKind.MissingInfoPlistKey, "Add NSMotionUsageDescription to the host app's Info.plist")
        } else null

    override suspend fun status(permission: Permission): PermissionResult {
        if (!CMMotionActivityManager.isActivityAvailable()) return PermissionResult.Unsupported
        return when (CMMotionActivityManager.authorizationStatus()) {
            CMAuthorizationStatusAuthorized -> PermissionResult.Granted
            CMAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
            CMAuthorizationStatusRestricted -> PermissionResult.Restricted
            else -> PermissionResult.NotDetermined
        }
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.Motion in batch && CMMotionActivityManager.isActivityAvailable()) {
            suspendCancellableCoroutine<Unit> { continuation ->
                val now = NSDate()
                manager.queryActivityStartingFromDate(now, now, NSOperationQueue.mainQueue) { _, _ ->
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
        }
        return batch.associateWith { status(it) }
    }
}