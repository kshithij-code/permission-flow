package dev.permissionkit

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** A provider request failure carrying a user-actionable [PermissionError]. */
open class PermissionProviderException(val error: PermissionError) : RuntimeException(error.message, error.cause)

/**
 * Platform implementation for an explicitly selected permission family.
 *
 * Providers are supplied to [PermissionManager.create] and are owned by the resulting manager. A provider must only
 * include permissions and device services that it implements on the current platform.
 */
interface PermissionProvider {
    /** Receives manager configuration before this provider is validated or subscribed. */
    fun configure(config: PermissionManagerConfig) = Unit
    /** Permissions implemented by this provider on the current platform. */
    val supportedPermissions: Set<Permission> get() = emptySet()

    /** Platform-default prerequisites for permissions implemented by this provider. */
    val defaultDependencies: Map<Permission, List<Dependency>> get() = emptyMap()

    /** Native callbacks indicating permissions whose state may have changed. */
    val nativeChanges: Flow<Set<Permission>> get() = emptyFlow()

    /** Device services implemented by this provider on the current platform. */
    val supportedServices: Set<DeviceService> get() = emptySet()

    /** Returns a configuration error, such as a missing Android manifest entry or iOS usage-description key. */
    fun configurationError(permission: Permission): PermissionError? = null

    /** Reads the current permission state without prompting. */
    suspend fun status(permission: Permission): PermissionResult = PermissionResult.Unsupported

    /** Splits permissions into native requests that may be presented together. */
    fun partition(permissions: Set<Permission>): List<Set<Permission>> = listOf(permissions)

    /** Performs one native request for [batch] and returns fresh permission states. */
    suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> =
        batch.associateWith { PermissionResult.Unsupported }

    /** Opens a provider-specific settings screen when [target] is handled by this family. */
    fun openSettings(target: SettingsTarget): Boolean = false

    /** Reads the current state of a service implemented by this provider. */
    suspend fun serviceState(service: DeviceService): ServiceState = ServiceState.Unsupported

    /** Emits state changes for a service implemented by this provider. */
    fun serviceChanges(service: DeviceService): Flow<ServiceState> = emptyFlow()

    /** Releases any provider-owned native observation resources when the manager closes. */
    fun close() = Unit
}