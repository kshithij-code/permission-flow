package dev.permissionkit

import kotlinx.coroutines.flow.Flow

enum class AppLifecycleEvent { Foreground, Background }

/** Thrown by platform code to fail a request with a specific [PermissionError]. */
internal class PermissionPlatformException(error: PermissionError) : PermissionProviderException(error)

/** Composed permission behavior passed to the shared engine; production instances route only to selected providers. */
internal interface PlatformPermissionDelegate : SettingsOpener {
    /** Selected provider dependency rules. */
    val defaultDependencies: Map<Permission, List<Dependency>>

    /** Native callbacks contributed by selected providers. */
    val nativeChanges: Flow<Set<Permission>>

    /** Null when the selected provider's host configuration is correct. */
    fun configurationError(permission: Permission): PermissionError?

    /** Read the current state. Must never prompt. */
    suspend fun status(permission: Permission): PermissionResult

    /** Split one dependency stage into native requests that a selected provider may perform together. */
    fun partition(permissions: Set<Permission>): List<Set<Permission>>

    /** Perform ONE native request for [batch] and return fresh states. May throw [PermissionPlatformException]. */
    suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult>

    override fun openSettings(target: SettingsTarget): Boolean
}

internal interface AppLifecycleObserver {
    /** Foreground/background transitions of the app (not of individual screens). */
    val events: Flow<AppLifecycleEvent>
}

internal interface DeviceServiceMonitor {
    suspend fun state(service: DeviceService): ServiceState
    fun changes(service: DeviceService): Flow<ServiceState>
}

/** Platform fallback for app/service settings not handled by a selected provider. */
internal fun interface SettingsOpener {
    fun openSettings(target: SettingsTarget): Boolean
}

internal class PlatformComponents(
    val delegate: PlatformPermissionDelegate,
    val lifecycle: AppLifecycleObserver,
    val services: DeviceServiceMonitor,
    val close: () -> Unit,
    val settings: SettingsOpener = delegate,
)

/** Used only as the base platform's no-provider permission behavior. */
internal object UnsupportedPlatformPermissionDelegate : PlatformPermissionDelegate {
    override val defaultDependencies: Map<Permission, List<Dependency>> = emptyMap()
    override val nativeChanges: Flow<Set<Permission>> = kotlinx.coroutines.flow.emptyFlow()
    override fun configurationError(permission: Permission): PermissionError? = null
    override suspend fun status(permission: Permission): PermissionResult = PermissionResult.Unsupported
    override fun partition(permissions: Set<Permission>): List<Set<Permission>> =
        if (permissions.isEmpty()) emptyList() else listOf(permissions)
    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> =
        batch.associateWith { PermissionResult.Unsupported }
    override fun openSettings(target: SettingsTarget): Boolean = false
}

internal expect fun createPlatformComponents(config: PermissionManagerConfig): PlatformComponents
