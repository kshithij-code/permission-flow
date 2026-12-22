package dev.permissionkit

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings

internal class AndroidSettingsDelegate(private val app: Application) : SettingsOpener {
    @SuppressLint("NewApi")
    override fun openSettings(target: SettingsTarget): Boolean {
        val pkg = Uri.parse("package:${app.packageName}")
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        val primary: Intent = when (target) {
            SettingsTarget.App -> appDetails
            SettingsTarget.Notifications -> appDetails
            is SettingsTarget.ForPermission -> appDetails
            is SettingsTarget.ForService -> when (target.service) {
                DeviceService.Location -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                DeviceService.Bluetooth -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                DeviceService.Nfc -> Intent(Settings.ACTION_NFC_SETTINGS)
                DeviceService.Camera -> appDetails // no system toggle for camera availability
            }
        }
        // Dedicated screens can be missing on some OEM builds: fall back to the app page.
        return tryStart(primary) || (primary !== appDetails && tryStart(appDetails))
    }

    private fun tryStart(intent: Intent): Boolean =
        runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}
