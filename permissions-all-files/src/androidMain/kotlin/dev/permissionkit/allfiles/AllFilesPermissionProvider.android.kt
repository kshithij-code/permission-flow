package dev.permissionkit.allfiles

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionKit
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.SettingsTarget

actual class AllFilesPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)
    private val sdk = Build.VERSION.SDK_INT

    override val supportedPermissions: Set<Permission> = setOf(Permission.ManageAllFiles)

    override fun configurationError(permission: Permission): PermissionError? {
        val required = if (sdk >= 30) listOf(Manifest.permission.MANAGE_EXTERNAL_STORAGE)
        else listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        val missing = required.filterNot(declared::contains)
        return if (missing.isEmpty()) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: " + missing.joinToString { "<uses-permission android:name=\"$it\"/>" },
        )
    }

    override suspend fun status(permission: Permission): PermissionResult {
        if (sdk >= 30) {
            if (Environment.isExternalStorageManager()) return PermissionResult.Granted
            return if (wasAsked()) PermissionResult.Denied else PermissionResult.NotDetermined
        }
        val permissions = listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (permissions.all(::granted)) return PermissionResult.Granted
        if (!wasAsked()) return PermissionResult.NotDetermined
        val activity = PermissionKit.currentActivity
        return if (activity != null && permissions.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }) {
            PermissionResult.Denied
        } else PermissionResult.PermanentlyDenied
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.ManageAllFiles in batch) {
            if (sdk >= 30 && !Environment.isExternalStorageManager()) {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${app.packageName}"))
                PermissionKit.launchSettingsForResult(intent)
            } else if (sdk < 30) {
                PermissionKit.requestRuntimePermissions(listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
            }
            prefs.edit().putBoolean("asked.${Permission.ManageAllFiles.id}", true).apply()
        }
        return batch.associateWith { status(it) }
    }

    override fun openSettings(target: SettingsTarget): Boolean {
        if (target !is SettingsTarget.ForPermission || target.permission != Permission.ManageAllFiles) return false
        if (sdk < 30) return false
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { app.startActivity(intent) }.isSuccess
    }

    private fun wasAsked() = prefs.getBoolean("asked.${Permission.ManageAllFiles.id}", false)
    private fun granted(permission: String) = ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)