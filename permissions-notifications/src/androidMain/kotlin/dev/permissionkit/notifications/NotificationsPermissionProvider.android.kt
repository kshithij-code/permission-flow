package dev.permissionkit.notifications

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionKit
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.SettingsTarget

actual class NotificationsPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)

    override val supportedPermissions: Set<Permission> = setOf(Permission.Notifications)

    override fun configurationError(permission: Permission): PermissionError? {
        if (Build.VERSION.SDK_INT < 33) return null
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        return if (Manifest.permission.POST_NOTIFICATIONS in declared) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: <uses-permission android:name=\"${Manifest.permission.POST_NOTIFICATIONS}\"/>",
        )
    }

    override suspend fun status(permission: Permission): PermissionResult {
        if (Build.VERSION.SDK_INT < 33) {
            return if (NotificationManagerCompat.from(app).areNotificationsEnabled()) PermissionResult.Granted
            else PermissionResult.PermanentlyDenied
        }
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            return PermissionResult.Granted
        }
        if (!prefs.getBoolean("asked.${Permission.Notifications.id}", false)) return PermissionResult.NotDetermined
        val activity = PermissionKit.currentActivity
        return if (activity != null && androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)) {
            PermissionResult.Denied
        } else PermissionResult.PermanentlyDenied
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Build.VERSION.SDK_INT >= 33 && Permission.Notifications in batch) {
            PermissionKit.requestRuntimePermissions(listOf(Manifest.permission.POST_NOTIFICATIONS))
            prefs.edit().putBoolean("asked.${Permission.Notifications.id}", true).apply()
        }
        return batch.associateWith { status(it) }
    }

    override fun openSettings(target: SettingsTarget): Boolean {
        if (target != SettingsTarget.Notifications && target != SettingsTarget.ForPermission(Permission.Notifications)) return false
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { app.startActivity(intent) }.isSuccess
    }
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)