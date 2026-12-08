package dev.permissionkit

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

internal actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

internal actual fun createPlatformComponents(config: PermissionManagerConfig): PlatformComponents {
    val appState = IosAppStateObserver()
    val bridges = IosNativeBridges()
    return PlatformComponents(
        delegate = IosPermissionDelegate(config.ios, appState, bridges),
        lifecycle = appState,
        services = IosDeviceServiceMonitor(bridges),
        close = { appState.close(); bridges.close() },
    )
}
