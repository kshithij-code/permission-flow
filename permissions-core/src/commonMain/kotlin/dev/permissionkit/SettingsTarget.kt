package dev.permissionkit

/** Where [PermissionManager.openSettings] should send the user. */
sealed interface SettingsTarget {
    /** The app's own settings page (all its permissions). Works on both platforms. */
    data object App : SettingsTarget
    /** App notification settings (Android: per-app notification screen; iOS 16+: notification settings, else app page). */
    data object Notifications : SettingsTarget
    /**
     * The most specific screen available for [permission]: Android special access (overlay, exact alarms, all files)
     * opens its own screen, notifications open notification settings, everything else the app page.
     */
    data class ForPermission(val permission: Permission) : SettingsTarget
    /**
     * The system screen that toggles a device service. Android: location / Bluetooth / NFC settings.
     * iOS has no public deep link for these, so it returns false: show your own instructions instead.
     */
    data class ForService(val service: DeviceService) : SettingsTarget
}
