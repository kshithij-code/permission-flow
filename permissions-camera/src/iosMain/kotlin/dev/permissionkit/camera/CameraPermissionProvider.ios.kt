package dev.permissionkit.camera

import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.DeviceService
import dev.permissionkit.ServiceState
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import platform.AVFoundation.*
import platform.Foundation.NSBundle
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

actual class CameraPermissionProvider actual constructor() : PermissionProvider {
    override val supportedPermissions: Set<Permission> = setOf(Permission.Camera)
    override val supportedServices: Set<DeviceService> = setOf(DeviceService.Camera)

    override fun configurationError(permission: Permission): PermissionError? =
        if (NSBundle.mainBundle.objectForInfoDictionaryKey("NSCameraUsageDescription") == null) {
            PermissionError(PermissionErrorKind.MissingInfoPlistKey, "Add NSCameraUsageDescription to the host app's Info.plist")
        } else null

    override suspend fun status(permission: Permission): PermissionResult = when (
        AVCaptureDevice.authorizationStatusForMediaType(mediaType = AVMediaTypeVideo)
    ) {
        AVAuthorizationStatusAuthorized -> PermissionResult.Granted
        AVAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        AVAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.Camera in batch) {
            suspendCancellableCoroutine<Unit> { continuation ->
                AVCaptureDevice.requestAccessForMediaType(mediaType = AVMediaTypeVideo) { if (continuation.isActive) continuation.resume(Unit) }
            }
        }
        return batch.associateWith { status(it) }
    }

    override suspend fun serviceState(service: DeviceService): ServiceState = cameraServiceState()

    override fun serviceChanges(service: DeviceService): Flow<ServiceState> = callbackFlow {
        val center = NSNotificationCenter.defaultCenter
        val connected = center.addObserverForName(AVCaptureDeviceWasConnectedNotification, null, NSOperationQueue.mainQueue) {
            trySend(cameraServiceState())
        }
        val disconnected = center.addObserverForName(AVCaptureDeviceWasDisconnectedNotification, null, NSOperationQueue.mainQueue) {
            trySend(cameraServiceState())
        }
        trySend(cameraServiceState())
        awaitClose {
            center.removeObserver(connected)
            center.removeObserver(disconnected)
        }
    }

    private fun cameraServiceState(): ServiceState =
        if (AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) != null) ServiceState.Enabled else ServiceState.Unsupported
}