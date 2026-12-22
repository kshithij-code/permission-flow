package dev.permissionkit.microphone

import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import platform.AVFoundation.*
import platform.Foundation.NSBundle
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

actual class MicrophonePermissionProvider actual constructor() : PermissionProvider {
    override val supportedPermissions: Set<Permission> = setOf(Permission.Microphone)

    override fun configurationError(permission: Permission): PermissionError? =
        if (NSBundle.mainBundle.objectForInfoDictionaryKey("NSMicrophoneUsageDescription") == null) {
            PermissionError(PermissionErrorKind.MissingInfoPlistKey, "Add NSMicrophoneUsageDescription to the host app's Info.plist")
        } else null

    override suspend fun status(permission: Permission): PermissionResult = when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeAudio)) {
        AVAuthorizationStatusAuthorized -> PermissionResult.Granted
        AVAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        AVAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.Microphone in batch) {
            suspendCancellableCoroutine<Unit> { continuation ->
                AVCaptureDevice.requestAccessForMediaType(AVMediaTypeAudio) { if (continuation.isActive) continuation.resume(Unit) }
            }
        }
        return batch.associateWith { status(it) }
    }
}