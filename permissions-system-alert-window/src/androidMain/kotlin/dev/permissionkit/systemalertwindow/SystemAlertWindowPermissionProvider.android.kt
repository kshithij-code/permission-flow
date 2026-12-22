package dev.permissionkit.systemalertwindow

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionKit
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.SettingsTarget

actual class SystemAlertWindowPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)

    override val supportedPermissions: Set<Permission> = setOf(Permission.SystemAlertWindow)

    override fun configurationError(permission: Permission): PermissionError? {
        if (Build.VERSION.SDK_INT < 23) return null
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        return if (Manifest.permission.SYSTEM_ALERT_WINDOW in declared) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: <uses-permission android:name=\"${Manifest.permission.SYSTEM_ALERT_WINDOW}\"/>",
        )
    }

    override suspend fun status(permission: Permission): PermissionResult =
        if (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(app)) PermissionResult.Granted
        else if (prefs.getBoolean("asked.${Permission.SystemAlertWindow.id}", false)) PermissionResult.Denied
        else PermissionResult.NotDetermined

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Build.VERSION.SDK_INT >= 23 && Permission.SystemAlertWindow in batch && !Settings.canDrawOverlays(app)) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}"))
            PermissionKit.launchSettingsForResult(intent)
            prefs.edit().putBoolean("asked.${Permission.SystemAlertWindow.id}", true).apply()
        }
        return batch.associateWith { status(it) }
    }

    override fun openSettings(target: SettingsTarget): Boolean {
        if (target !is SettingsTarget.ForPermission || target.permission != Permission.SystemAlertWindow) return false
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { app.startActivity(intent) }.isSuccess
    }
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)