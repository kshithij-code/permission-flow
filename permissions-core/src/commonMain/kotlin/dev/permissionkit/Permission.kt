package dev.permissionkit

/**
 * A runtime permission or special access the library can monitor and request.
 * Not every permission exists on every platform; unsupported ones resolve to [PermissionResult.Unsupported].
 */
sealed class Permission(
    /** Stable identifier used for platform bookkeeping and diagnostics. */
    val id: String,
) {
    /** Fine-grained location access. Android may report selected approximate access as [PermissionResult.Limited]. */
    data object FineLocation : Permission("location.fine")
    /** Approximate/Coarse location access. */
    data object CoarseLocation : Permission("location.coarse")
    /** Location access while the app is in the background; platform prerequisite rules are applied automatically. */
    data object BackgroundLocation : Permission("location.background")
    /** Camera capture access. */
    data object Camera : Permission("camera")
    /** Audio recording access. */
    data object Microphone : Permission("microphone")
    /** Notification authorization. On older Android versions this may only be readable, not requestable. */
    data object Notifications : Permission("notifications")
    /** Photo-library or image-media access; some platform versions support limited selection. */
    data object Photos : Permission("media.photos")
    /** Video-library or video-media access; some platform versions support limited selection. */
    data object Videos : Permission("media.videos")
    /** Android 13+ READ_MEDIA_AUDIO. Unsupported on iOS. */
    data object AudioMedia : Permission("media.audio")
    /** Contacts access. */
    data object Contacts : Permission("contacts")
    /** Calendar access. */
    data object Calendar : Permission("calendar")
    /** iOS speech recognition. Unsupported on Android (use [Microphone]). */
    data object Speech : Permission("speech")
    /** Motion or activity-recognition access. */
    data object Motion : Permission("motion")
    /** Permission to scan for nearby Bluetooth devices. */
    data object BluetoothScan : Permission("bluetooth.scan")
    /** Permission to connect to nearby Bluetooth devices. */
    data object BluetoothConnect : Permission("bluetooth.connect")
    /** Permission to advertise over Bluetooth. */
    data object BluetoothAdvertise : Permission("bluetooth.advertise")
    /** Android special access (opens Settings). Unsupported on iOS. */
    data object SystemAlertWindow : Permission("special.overlay")
    /** Android exact-alarm special access (opens Settings). Unsupported on iOS. */
    data object ScheduleExactAlarms : Permission("special.exact_alarms")
    /** Android manage-all-files special access (opens Settings). Unsupported on iOS. */
    data object ManageAllFiles : Permission("special.all_files")

    companion object {
        /** All permission identifiers supported by this library, including identifiers unsupported on some platforms. */
        val all: List<Permission>
            get() = listOf(
                FineLocation, CoarseLocation, BackgroundLocation, Camera, Microphone, Notifications,
                Photos, Videos, AudioMedia, Contacts, Calendar, Speech, Motion, BluetoothScan,
                BluetoothConnect, BluetoothAdvertise, SystemAlertWindow, ScheduleExactAlarms, ManageAllFiles,
            )
    }
}

/**
 * A prerequisite rule: at least one permission in [anyOf] must have access before the dependent permission is requested.
 * If none is already granted, alternatives are considered in list order.
 */
data class Dependency(val anyOf: List<Permission>) {
    /** Creates a prerequisite rule from alternative permissions, in evaluation order. */
    constructor(vararg alternatives: Permission) : this(alternatives.toList())
}
