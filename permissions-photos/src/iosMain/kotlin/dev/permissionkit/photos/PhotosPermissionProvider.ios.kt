package dev.permissionkit.photos

import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSBundle
import platform.Photos.*
import platform.UIKit.UIDevice
import kotlin.coroutines.resume

actual class PhotosPermissionProvider actual constructor() : PermissionProvider {
    override val supportedPermissions: Set<Permission> = setOf(Permission.Photos)

    override fun configurationError(permission: Permission): PermissionError? =
        if (NSBundle.mainBundle.objectForInfoDictionaryKey("NSPhotoLibraryUsageDescription") == null) {
            PermissionError(PermissionErrorKind.MissingInfoPlistKey, "Add NSPhotoLibraryUsageDescription to the host app's Info.plist")
        } else null

    override suspend fun status(permission: Permission): PermissionResult = when (
        if (iosMajorVersion() >= 14) PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelReadWrite)
        else PHPhotoLibrary.authorizationStatus()
    ) {
        PHAuthorizationStatusAuthorized -> PermissionResult.Granted
        PHAuthorizationStatusLimited -> PermissionResult.Limited
        PHAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        PHAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.Photos in batch) {
            suspendCancellableCoroutine<Unit> { continuation ->
                if (iosMajorVersion() >= 14) {
                    PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelReadWrite) { if (continuation.isActive) continuation.resume(Unit) }
                } else {
                    PHPhotoLibrary.requestAuthorization { if (continuation.isActive) continuation.resume(Unit) }
                }
            }
        }
        return batch.associateWith { status(it) }
    }

    private fun iosMajorVersion(): Int = UIDevice.currentDevice.systemVersion.substringBefore('.').toIntOrNull() ?: 0
}