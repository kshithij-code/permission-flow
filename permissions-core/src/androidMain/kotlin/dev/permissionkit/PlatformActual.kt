package dev.permissionkit

internal actual fun currentTimeMillis(): Long = System.currentTimeMillis()

internal actual fun createPlatformComponents(config: PermissionManagerConfig): PlatformComponents {
    val app = AndroidPlatform.requireApp()
    return PlatformComponents(
        delegate = AndroidPermissionDelegate(app, AndroidPlatform.activities),
        lifecycle = AndroidLifecycleObserver(),
        services = AndroidDeviceServiceMonitor(app),
        close = {}, // observers are collector-scoped and release themselves when the manager scope is cancelled
    )
}
