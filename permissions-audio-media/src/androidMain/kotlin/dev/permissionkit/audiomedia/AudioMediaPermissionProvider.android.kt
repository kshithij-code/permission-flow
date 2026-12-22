package dev.permissionkit.audiomedia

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
import java.util.concurrent.ConcurrentHashMap

actual class AudioMediaPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)
    private val lastKnown = ConcurrentHashMap<Permission, PermissionResult>()
    private val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    override val supportedPermissions: Set<Permission> = setOf(Permission.AudioMedia)

    override fun configurationError(permission: Permission): PermissionError? {
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        return if (this.permission in declared) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: <uses-permission android:name=\"${this.permission}\"/>",
        )
    }

    override suspend fun status(permission: Permission): PermissionResult {
        if (ContextCompat.checkSelfPermission(app, this.permission) == PackageManager.PERMISSION_GRANTED) {
            return PermissionResult.Granted.also { lastKnown[permission] = it }
        }
        if (!wasAsked(permission)) return PermissionResult.NotDetermined
        val activity = PermissionKit.currentActivity
        val result = if (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, this.permission)) {
            PermissionResult.Denied
        } else lastKnown[permission]?.takeIf { !it.hasAccess } ?: PermissionResult.PermanentlyDenied
        lastKnown[permission] = result
        return result
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.AudioMedia in batch) {
            PermissionKit.requestRuntimePermissions(listOf(permission))
            prefs.edit().putBoolean("asked.${Permission.AudioMedia.id}", true).apply()
        }
        return batch.associateWith { status(it) }
    }

    private fun wasAsked(permission: Permission) = prefs.getBoolean("asked.${permission.id}", false)
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)