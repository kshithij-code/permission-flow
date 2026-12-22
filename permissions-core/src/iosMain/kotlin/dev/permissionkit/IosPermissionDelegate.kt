package dev.permissionkit

import platform.Foundation.*
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

internal class IosSettingsDelegate : SettingsOpener {

    override fun openSettings(target: SettingsTarget): Boolean {
        val urlString = when (target) {
            SettingsTarget.App ->
                UIApplicationOpenSettingsURLString

            SettingsTarget.Notifications ->
                UIApplicationOpenSettingsURLString

            is SettingsTarget.ForPermission ->
                UIApplicationOpenSettingsURLString

            is SettingsTarget.ForService -> null
        } ?: return false

        val url = NSURL.URLWithString(urlString) ?: return false

        dispatch_async(dispatch_get_main_queue()) {
            UIApplication.sharedApplication.openURL(
                url,
                options = emptyMap<Any?, Any?>(),
                completionHandler = { success ->
                    println("Settings opened: $success")
                }
            )
        }

        return true
    }
}
