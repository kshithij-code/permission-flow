package dev.permissionkit

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

internal fun composePlatformComponents(providers: List<PermissionProvider>, platform: PlatformComponents): PlatformComponents {
    val delegate = SelectedPermissionDelegate(providers, platform.settings)
    val services = SelectedDeviceServiceMonitor(providers, platform.services)
    return PlatformComponents(
        delegate = delegate,
        lifecycle = platform.lifecycle,
        services = services,
        close = {
            try {
                platform.close()
            } finally {
                providers.forEach(PermissionProvider::close)
            }
        },
        settings = platform.settings,
    )
}

internal fun validatePermissionProviders(providers: List<PermissionProvider>) {
    SelectedPermissionDelegate(providers, SettingsOpener { false })
    SelectedDeviceServiceMonitor(providers)
}

internal class SelectedPermissionDelegate(
    private val providers: List<PermissionProvider>,
    private val settingsFallback: SettingsOpener,
) : PlatformPermissionDelegate {
    private val providerByPermission = buildMap {
        for (provider in providers) {
            for (permission in provider.supportedPermissions) {
                require(put(permission, provider) == null) {
                    "More than one permission provider handles ${permission.id}"
                }
            }
        }
    }

    override val defaultDependencies: Map<Permission, List<Dependency>> = buildMap {
        providers.forEach { putAll(it.defaultDependencies) }
    }

    override val nativeChanges: Flow<Set<Permission>> = if (providers.isEmpty()) {
        emptyFlow()
    } else {
        merge(*providers.map { provider ->
            provider.nativeChanges
                .map { changed -> changed intersect provider.supportedPermissions }
                .filter { it.isNotEmpty() }
        }.toTypedArray())
    }

    override fun configurationError(permission: Permission): PermissionError? =
        providerByPermission[permission]?.configurationError(permission)

    override suspend fun status(permission: Permission): PermissionResult =
        providerByPermission[permission]?.status(permission) ?: PermissionResult.Unsupported

    override fun partition(permissions: Set<Permission>): List<Set<Permission>> = buildList {
        for (provider in providers) {
            val owned = permissions intersect provider.supportedPermissions
            if (owned.isEmpty()) continue

            val partitions = provider.partition(owned)
            val seen = LinkedHashSet<Permission>()
            for (partition in partitions) {
                require(partition.isNotEmpty() && partition.all { it in owned } && seen.addAllUnique(partition)) {
                    "Permission provider returned invalid request partitions"
                }
                add(partition)
            }
            require(seen == owned) { "Permission provider request partitions must cover all owned permissions" }
        }
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> = buildMap {
        for ((provider, permissions) in batch.groupBy { providerByPermission[it] }) {
            require(provider != null) { "Cannot request a permission without a selected provider" }
            val results = provider.request(permissions.toSet())
            require(results.keys == permissions.toSet()) { "Permission provider must return a result for every requested permission" }
            putAll(results)
        }
    }

    override fun openSettings(target: SettingsTarget): Boolean =
        providers.any { it.openSettings(target) } || settingsFallback.openSettings(target)
}

internal class SelectedDeviceServiceMonitor(
    providers: List<PermissionProvider>,
    private val platformFallback: DeviceServiceMonitor? = null,
) : DeviceServiceMonitor {
    private val providerByService = buildMap {
        for (provider in providers) {
            for (service in provider.supportedServices) {
                require(put(service, provider) == null) {
                    "More than one permission provider monitors $service"
                }
            }
        }
    }

    override suspend fun state(service: DeviceService): ServiceState =
        providerByService[service]?.serviceState(service)
            ?: if (service == DeviceService.Nfc) platformFallback?.state(service) ?: ServiceState.Unsupported
            else ServiceState.Unsupported

    override fun changes(service: DeviceService): Flow<ServiceState> =
        providerByService[service]?.serviceChanges(service)
            ?: if (service == DeviceService.Nfc) platformFallback?.changes(service) ?: emptyFlow()
            else emptyFlow()
}

private fun <T> MutableSet<T>.addAllUnique(values: Set<T>): Boolean {
    for (value in values) if (!add(value)) return false
    return true
}