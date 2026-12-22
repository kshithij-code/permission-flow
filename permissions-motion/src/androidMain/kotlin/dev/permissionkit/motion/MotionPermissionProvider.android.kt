package dev.permissionkit.motion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionKit
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult

actual class MotionPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)

    override val supportedPermissions: Set<Permission> = setOf(Permission.Motion)

    override fun configurationError(permission: Permission): PermissionError? {
        if (Build.VERSION.SDK_INT < 29) return null
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        return if (Manifest.permission.ACTIVITY_RECOGNITION in declared) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: <uses-permission android:name=\"${Manifest.permission.ACTIVITY_RECOGNITION}\"/>",
        )
    }

    override suspend fun status(permission: Permission): PermissionResult {
        if (Build.VERSION.SDK_INT < 29) return PermissionResult.Granted
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED) {
            return PermissionResult.Granted
        }
        if (!wasAsked()) return PermissionResult.NotDetermined
        val activity = PermissionKit.currentActivity
        return if (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACTIVITY_RECOGNITION)) {
            PermissionResult.Denied
        } else PermissionResult.PermanentlyDenied
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Build.VERSION.SDK_INT >= 29 && Permission.Motion in batch) {
            PermissionKit.requestRuntimePermissions(listOf(Manifest.permission.ACTIVITY_RECOGNITION))
            prefs.edit().putBoolean("asked.${Permission.Motion.id}", true).apply()
        }
        return batch.associateWith { status(it) }
    }

    private fun wasAsked() = prefs.getBoolean("asked.${Permission.Motion.id}", false)
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)