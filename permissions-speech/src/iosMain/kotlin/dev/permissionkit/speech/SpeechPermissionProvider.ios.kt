package dev.permissionkit.speech

import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSBundle
import platform.Speech.*
import kotlin.coroutines.resume

actual class SpeechPermissionProvider actual constructor() : PermissionProvider {
    override val supportedPermissions: Set<Permission> = setOf(Permission.Speech)

    override fun configurationError(permission: Permission): PermissionError? =
        if (NSBundle.mainBundle.objectForInfoDictionaryKey("NSSpeechRecognitionUsageDescription") == null) {
            PermissionError(PermissionErrorKind.MissingInfoPlistKey, "Add NSSpeechRecognitionUsageDescription to the host app's Info.plist")
        } else null

    override suspend fun status(permission: Permission): PermissionResult = when (SFSpeechRecognizer.authorizationStatus()) {
        SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusAuthorized -> PermissionResult.Granted
        SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.Speech in batch) {
            suspendCancellableCoroutine<Unit> { continuation ->
                SFSpeechRecognizer.requestAuthorization { if (continuation.isActive) continuation.resume(Unit) }
            }
        }
        return batch.associateWith { status(it) }
    }
}