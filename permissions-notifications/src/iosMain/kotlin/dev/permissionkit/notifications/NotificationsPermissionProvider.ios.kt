package dev.permissionkit.notifications

import dev.permissionkit.IosNotificationOption
import dev.permissionkit.Permission
import dev.permissionkit.PermissionManagerConfig
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.SettingsTarget
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenNotificationSettingsURLString
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UIKit.UIDevice
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNNotificationSettings
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.coroutines.resume
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

actual class NotificationsPermissionProvider actual constructor() : PermissionProvider {
    private var options = PermissionManagerConfig().ios

    override val supportedPermissions: Set<Permission> = setOf(Permission.Notifications)

    override fun configure(config: PermissionManagerConfig) {
        options = config.ios
    }

    override suspend fun status(permission: Permission): PermissionResult = suspendCancellableCoroutine { continuation ->
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            val result = when ((settings as? UNNotificationSettings)?.authorizationStatus) {
                UNAuthorizationStatusAuthorized, UNAuthorizationStatusEphemeral -> PermissionResult.Granted
                UNAuthorizationStatusProvisional -> PermissionResult.Limited
                UNAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
                else -> PermissionResult.NotDetermined
            }
            if (continuation.isActive) continuation.resume(result)
        }
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.Notifications in batch) {
            var bits = 0uL
            if (IosNotificationOption.Alert in options.notificationOptions) bits = bits or UNAuthorizationOptionAlert
            if (IosNotificationOption.Badge in options.notificationOptions) bits = bits or UNAuthorizationOptionBadge
            if (IosNotificationOption.Sound in options.notificationOptions) bits = bits or UNAuthorizationOptionSound
            suspendCancellableCoroutine<Unit> { continuation ->
                UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(bits) { _, _ ->
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
        }
        return batch.associateWith { status(it) }
    }

    override fun openSettings(target: SettingsTarget): Boolean {
        if (target != SettingsTarget.Notifications && target != SettingsTarget.ForPermission(Permission.Notifications)) return false
        val urlString = if (iosMajorVersion() >= 16) UIApplicationOpenNotificationSettingsURLString else UIApplicationOpenSettingsURLString
        val url = NSURL.URLWithString(urlString) ?: return false
        dispatch_async(dispatch_get_main_queue()) {
            UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any?>(), completionHandler = null)
        }
        return true
    }

    private fun iosMajorVersion(): Int = UIDevice.currentDevice.systemVersion.substringBefore('.').toIntOrNull() ?: 0
}