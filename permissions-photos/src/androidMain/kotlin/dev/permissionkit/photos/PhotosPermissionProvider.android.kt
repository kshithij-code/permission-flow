package dev.permissionkit.photos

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

actual class PhotosPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)
    private val lastKnown = ConcurrentHashMap<Permission, PermissionResult>()
    private val sdk = Build.VERSION.SDK_INT

    override val supportedPermissions: Set<Permission> = setOf(Permission.Photos)

    override fun configurationError(permission: Permission): PermissionError? {
        val needed = requestPermissions() - listOf(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        val missing = needed.filterNot(declared::contains)
        return if (missing.isEmpty()) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: " + missing.joinToString { "<uses-permission android:name=\"$it\"/>" },
        )
    }

    override suspend fun status(permission: Permission): PermissionResult {
        val full = when {
            sdk >= 33 -> listOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (full.all(::granted)) return PermissionResult.Granted.also { lastKnown[permission] = it }
        if (sdk >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)) return PermissionResult.Limited
        if (!wasAsked(permission)) return PermissionResult.NotDetermined
        val requestable = full
        val activity = PermissionKit.currentActivity
        val result = if (activity != null && requestable.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }) {
            PermissionResult.Denied
        } else lastKnown[permission]?.takeIf { !it.hasAccess } ?: PermissionResult.PermanentlyDenied
        lastKnown[permission] = result
        return result
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.Photos in batch) {
            PermissionKit.requestRuntimePermissions(requestPermissions())
            prefs.edit().putBoolean("asked.${Permission.Photos.id}", true).apply()
        }
        return batch.associateWith { status(it) }
    }

    private fun requestPermissions(): List<String> = when {
        sdk >= 34 -> listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        sdk >= 33 -> listOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED
    private fun wasAsked(permission: Permission) = prefs.getBoolean("asked.${permission.id}", false)
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)