package dev.permissionkit

import android.Manifest
import android.Manifest.permission.ACCESS_BACKGROUND_LOCATION
import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.ACTIVITY_RECOGNITION
import android.Manifest.permission.BLUETOOTH_ADVERTISE
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.CAMERA
import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.READ_CALENDAR
import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_AUDIO
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.Manifest.permission.RECORD_AUDIO
import android.Manifest.permission.WRITE_EXTERNAL_STORAGE

internal enum class SpecialKind(val manifestName: String) {
    Overlay(Manifest.permission.SYSTEM_ALERT_WINDOW),
    ExactAlarm("android.permission.SCHEDULE_EXACT_ALARM"),
    AllFiles("android.permission.MANAGE_EXTERNAL_STORAGE"),
}

/** How a library [Permission] maps onto Android at a given API level. */
internal sealed interface AndroidSpec {
    /**
     * @param request manifest permissions passed to the system dialog
     * @param full    permissions that mean "Granted" (all of them, or any if [anyFull])
     * @param limited permissions that mean "Limited" (for example, approximate location or selected photos)
     */
    class Runtime(
        val request: List<String>,
        val full: List<String> = request,
        val anyFull: Boolean = false,
        val limited: List<String> = emptyList(),
    ) : AndroidSpec
    data object AlwaysGranted : AndroidSpec      // not a runtime permission at this API level
    data object Unsupported : AndroidSpec
    data object LegacyNotifications : AndroidSpec // < API 33: enabled/disabled only, cannot be requested
    class Special(val kind: SpecialKind) : AndroidSpec
}

internal fun androidSpec(p: Permission, sdk: Int): AndroidSpec = when (p) {
    Permission.FineLocation -> AndroidSpec.Runtime(request = listOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION), full = listOf(ACCESS_FINE_LOCATION), limited = listOf(ACCESS_COARSE_LOCATION))
    Permission.CoarseLocation -> AndroidSpec.Runtime(request = listOf(ACCESS_COARSE_LOCATION), full = listOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION), anyFull = true)
    Permission.BackgroundLocation ->
        if (sdk >= 29) AndroidSpec.Runtime(request = listOf(ACCESS_BACKGROUND_LOCATION))
        else AndroidSpec.Runtime(request = emptyList(), full = listOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION), anyFull = true)
    Permission.Camera -> AndroidSpec.Runtime(listOf(CAMERA))
    Permission.Microphone -> AndroidSpec.Runtime(listOf(RECORD_AUDIO))
    Permission.Notifications -> if (sdk >= 33) AndroidSpec.Runtime(listOf(POST_NOTIFICATIONS)) else AndroidSpec.LegacyNotifications
    Permission.Photos -> when {
        sdk >= 34 -> AndroidSpec.Runtime(request = listOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED), full = listOf(READ_MEDIA_IMAGES), limited = listOf(READ_MEDIA_VISUAL_USER_SELECTED))
        sdk >= 33 -> AndroidSpec.Runtime(listOf(READ_MEDIA_IMAGES))
        else -> AndroidSpec.Runtime(listOf(READ_EXTERNAL_STORAGE))
    }
    Permission.Videos -> when {
        sdk >= 34 -> AndroidSpec.Runtime(request = listOf(READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED), full = listOf(READ_MEDIA_VIDEO), limited = listOf(READ_MEDIA_VISUAL_USER_SELECTED))
        sdk >= 33 -> AndroidSpec.Runtime(listOf(READ_MEDIA_VIDEO))
        else -> AndroidSpec.Runtime(listOf(READ_EXTERNAL_STORAGE))
    }
    Permission.AudioMedia -> if (sdk >= 33) AndroidSpec.Runtime(listOf(READ_MEDIA_AUDIO)) else AndroidSpec.Runtime(listOf(READ_EXTERNAL_STORAGE))
    Permission.Contacts -> AndroidSpec.Runtime(listOf(READ_CONTACTS))
    Permission.Calendar -> AndroidSpec.Runtime(listOf(READ_CALENDAR))
    Permission.Speech -> AndroidSpec.Unsupported
    Permission.Motion -> if (sdk >= 29) AndroidSpec.Runtime(listOf(ACTIVITY_RECOGNITION)) else AndroidSpec.AlwaysGranted
    Permission.BluetoothScan -> if (sdk >= 31) AndroidSpec.Runtime(listOf(BLUETOOTH_SCAN)) else AndroidSpec.Runtime(listOf(ACCESS_FINE_LOCATION))
    Permission.BluetoothConnect -> if (sdk >= 31) AndroidSpec.Runtime(listOf(BLUETOOTH_CONNECT)) else AndroidSpec.AlwaysGranted
    Permission.BluetoothAdvertise -> if (sdk >= 31) AndroidSpec.Runtime(listOf(BLUETOOTH_ADVERTISE)) else AndroidSpec.AlwaysGranted
    Permission.SystemAlertWindow -> AndroidSpec.Special(SpecialKind.Overlay)
    Permission.ScheduleExactAlarms -> if (sdk >= 31) AndroidSpec.Special(SpecialKind.ExactAlarm) else AndroidSpec.AlwaysGranted
    Permission.ManageAllFiles ->
        if (sdk >= 30) AndroidSpec.Special(SpecialKind.AllFiles)
        else AndroidSpec.Runtime(listOf(READ_EXTERNAL_STORAGE, WRITE_EXTERNAL_STORAGE))
}
