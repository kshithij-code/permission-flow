package dev.permissionkit.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import dev.permissionkit.DeviceService
import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionKit
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.ServiceState
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.ConcurrentHashMap

actual class CameraPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", android.content.Context.MODE_PRIVATE)
    private val lastKnown = ConcurrentHashMap<Permission, PermissionResult>()

    override val supportedPermissions: Set<Permission> = setOf(Permission.Camera)
    override val supportedServices: Set<DeviceService> = setOf(DeviceService.Camera)

    override fun configurationError(permission: Permission): PermissionError? {
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        return if (Manifest.permission.CAMERA in declared) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: <uses-permission android:name=\"${Manifest.permission.CAMERA}\"/>",
        )
    }

    override suspend fun status(permission: Permission): PermissionResult {
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            return PermissionResult.Granted.also { lastKnown[permission] = it }
        }
        if (!wasAsked(permission)) return PermissionResult.NotDetermined
        val activity = PermissionKit.currentActivity
        val result = if (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)) {
            PermissionResult.Denied
        } else {
            lastKnown[permission]?.takeIf { !it.hasAccess } ?: PermissionResult.PermanentlyDenied
        }
        lastKnown[permission] = result
        return result
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (batch.any { it == Permission.Camera }) {
            PermissionKit.requestRuntimePermissions(listOf(Manifest.permission.CAMERA))
            prefs.edit().putBoolean("asked.${Permission.Camera.id}", true).apply()
        }
        return batch.associateWith { status(it) }
    }

    override suspend fun serviceState(service: DeviceService): ServiceState =
        if (cameraIds().isEmpty()) ServiceState.Unsupported else ServiceState.Enabled

    override fun serviceChanges(service: DeviceService): Flow<ServiceState> = callbackFlow {
        val manager = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ids = cameraIds()
        if (ids.isEmpty()) {
            trySend(ServiceState.Unsupported)
            awaitClose { }
            return@callbackFlow
        }
        val unavailable = HashSet<String>()
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(id: String) {
                unavailable.remove(id)
                trySend(if (unavailable.containsAll(ids)) ServiceState.Disabled else ServiceState.Enabled)
            }

            override fun onCameraUnavailable(id: String) {
                unavailable.add(id)
                trySend(if (unavailable.containsAll(ids)) ServiceState.Disabled else ServiceState.Enabled)
            }
        }
        manager.registerAvailabilityCallback(callback, Handler(Looper.getMainLooper()))
        awaitClose { manager.unregisterAvailabilityCallback(callback) }
    }

    private fun cameraIds(): Set<String> = runCatching {
        (app.getSystemService(Context.CAMERA_SERVICE) as CameraManager).cameraIdList.toSet()
    }.getOrDefault(emptySet())

    private fun wasAsked(permission: Permission) = prefs.getBoolean("asked.${permission.id}", false)
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)