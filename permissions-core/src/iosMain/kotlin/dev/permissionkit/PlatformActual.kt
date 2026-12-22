package dev.permissionkit

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

internal actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

internal actual fun createPlatformComponents(config: PermissionManagerConfig): PlatformComponents {
    val appState = IosAppStateObserver()
    return PlatformComponents(
        delegate = UnsupportedPlatformPermissionDelegate,
        lifecycle = appState,
        services = IosDeviceServiceMonitor(),
        close = { appState.close() },
        settings = IosSettingsDelegate(),
    )
}
