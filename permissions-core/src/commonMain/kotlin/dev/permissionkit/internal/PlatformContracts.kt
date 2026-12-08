package dev.permissionkit

import kotlinx.coroutines.flow.Flow

enum class AppLifecycleEvent { Foreground, Background }

/** Thrown by platform code to fail a request with a specific [PermissionError]. */
internal class PermissionPlatformException(val error: PermissionError) : RuntimeException(error.message, error.cause)

/** Everything platform-specific about permissions. Implemented in androidMain / iosMain and by test fakes. */
internal interface PlatformPermissionDelegate {
    /** Platform-specific dependency rules. Android and iOS deliberately differ. */
    val defaultDependencies: Map<Permission, List<Dependency>>

    /** Native "something may have changed" callbacks (iOS location/Bluetooth delegates). Android: empty. */
    val nativeChanges: Flow<Set<Permission>>

    /** Null when the host app is correctly configured (manifest entry / Info.plist key). */
    fun configurationError(permission: Permission): PermissionError?

    /** Read the current state. Must never prompt. */
    suspend fun status(permission: Permission): PermissionResult

    /** Split one dependency stage into native requests that may run together (Android: one batch; iOS: per native authorization). */
    fun partition(permissions: Set<Permission>): List<Set<Permission>>

    /** Perform ONE native request for [batch] and return fresh states. May throw [PermissionPlatformException]. */
    suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult>

    fun openSettings(target: SettingsTarget): Boolean
}

internal interface AppLifecycleObserver {
    /** Foreground/background transitions of the app (not of individual screens). */
    val events: Flow<AppLifecycleEvent>
}

internal interface DeviceServiceMonitor {
    suspend fun state(service: DeviceService): ServiceState
    fun changes(service: DeviceService): Flow<ServiceState>
}

internal class PlatformComponents(
    val delegate: PlatformPermissionDelegate,
    val lifecycle: AppLifecycleObserver,
    val services: DeviceServiceMonitor,
    val close: () -> Unit,
)

internal expect fun createPlatformComponents(config: PermissionManagerConfig): PlatformComponents
