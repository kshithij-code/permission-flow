package dev.permissionkit.exactalarms

import android.Manifest
import android.app.AlarmManager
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

actual class ExactAlarmsPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)
    private val sdk = Build.VERSION.SDK_INT

    override val supportedPermissions: Set<Permission> = setOf(Permission.ScheduleExactAlarms)

    override fun configurationError(permission: Permission): PermissionError? {
        if (sdk < 31) return null
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        return if (Manifest.permission.SCHEDULE_EXACT_ALARM in declared) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: <uses-permission android:name=\"${Manifest.permission.SCHEDULE_EXACT_ALARM}\"/>",
        )
    }

    override suspend fun status(permission: Permission): PermissionResult =
        if (sdk < 31 || alarmManager()?.canScheduleExactAlarms() == true) PermissionResult.Granted
        else if (prefs.getBoolean("asked.${Permission.ScheduleExactAlarms.id}", false)) PermissionResult.Denied
        else PermissionResult.NotDetermined

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (sdk >= 31 && Permission.ScheduleExactAlarms in batch && alarmManager()?.canScheduleExactAlarms() != true) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${app.packageName}"))
            PermissionKit.launchSettingsForResult(intent)
            prefs.edit().putBoolean("asked.${Permission.ScheduleExactAlarms.id}", true).apply()
        }
        return batch.associateWith { status(it) }
    }

    override fun openSettings(target: SettingsTarget): Boolean {
        if (target !is SettingsTarget.ForPermission || target.permission != Permission.ScheduleExactAlarms) return false
        if (sdk < 31) return false
        val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { app.startActivity(intent) }.isSuccess
    }

    private fun alarmManager() = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)