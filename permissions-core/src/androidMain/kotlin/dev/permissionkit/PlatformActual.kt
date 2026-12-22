package dev.permissionkit

internal actual fun currentTimeMillis(): Long = System.currentTimeMillis()

internal actual fun createPlatformComponents(config: PermissionManagerConfig): PlatformComponents {
    val app = AndroidPlatform.requireApp()
    return PlatformComponents(
        delegate = UnsupportedPlatformPermissionDelegate,
        lifecycle = AndroidLifecycleObserver(),
        services = AndroidDeviceServiceMonitor(app),
        close = {}, // observers are collector-scoped and release themselves when the manager scope is cancelled
        settings = AndroidSettingsDelegate(app),
    )
}
