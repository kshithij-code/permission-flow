package dev.permissionkit

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PermissionProviderTest {
    @Test fun selectedProvidersHandleOnlyTheirPermissionsAndAbsentFamiliesAreUnsupported() = runTest {
        val camera = TestProvider(setOf(Permission.Camera))
        val fallback = FakeDelegate()
        val providers = listOf(camera)
        val components = composePlatformComponents(
            providers,
            PlatformComponents(fallback, FakeLifecycle(), FakeServices()) {},
        )
        val manager = createPermissionManager(
            components,
            PermissionManagerConfig(),
            StandardTestDispatcher(testScheduler),
        ) { 0L }

        val result = manager.request(setOf(Permission.Camera, Permission.Contacts))
        advanceUntilIdle()

        assertEquals(PermissionResult.Granted, result.results.getValue(Permission.Camera).state)
        assertEquals(RequestOutcome.Unsupported, result.results.getValue(Permission.Contacts).outcome)
        assertEquals(listOf<Set<Permission>>(setOf(Permission.Camera)), camera.requestLog)
        assertTrue(fallback.requestLog.isEmpty())
        manager.close()
        assertEquals(1, camera.closed)
    }

    @Test fun providersContributeDependenciesAndPartitionRequests() = runTest {
        val location = TestProvider(
            setOf(Permission.FineLocation, Permission.BackgroundLocation),
            defaultDependencies = mapOf(Permission.BackgroundLocation to listOf(Dependency(Permission.FineLocation))),
            splitRequests = true,
        )
        val fallback = FakeDelegate()
        val delegate = SelectedPermissionDelegate(listOf(location), fallback)

        assertEquals(location.defaultDependencies, delegate.defaultDependencies)
        assertEquals(
            listOf(setOf(Permission.FineLocation), setOf(Permission.BackgroundLocation)),
            delegate.partition(setOf(Permission.FineLocation, Permission.BackgroundLocation)),
        )
    }

    @Test fun selectedProviderConfigurationErrorsPreventRequests() = runTest {
        val provider = TestProvider(setOf(Permission.Camera)).apply {
            configurationErrors[Permission.Camera] = PermissionError(PermissionErrorKind.MissingManifestEntry, "missing declaration")
        }
        val manager = createPermissionManager(
            PlatformComponents(SelectedPermissionDelegate(listOf(provider), FakeDelegate()), FakeLifecycle(), SelectedDeviceServiceMonitor(listOf(provider))) {},
            PermissionManagerConfig(),
            StandardTestDispatcher(testScheduler),
        ) { 0L }

        val result = manager.request(Permission.Camera)

        assertEquals(RequestOutcome.Failed, result.outcome)
        assertTrue(provider.requestLog.isEmpty())
        manager.close()
    }

    @Test fun duplicatePermissionCoverageIsRejected() {
        val first = TestProvider(setOf(Permission.Camera))
        val second = TestProvider(setOf(Permission.Camera))

        val error = assertFailsWith<IllegalArgumentException> {
            SelectedPermissionDelegate(listOf(first, second), FakeDelegate())
        }

        assertTrue(error.message.orEmpty().contains(Permission.Camera.id))
    }

    @Test fun duplicateServiceCoverageIsRejected() {
        val first = TestProvider(emptySet(), supportedServices = setOf(DeviceService.Location))
        val second = TestProvider(emptySet(), supportedServices = setOf(DeviceService.Location))

        assertFailsWith<IllegalArgumentException> {
            SelectedDeviceServiceMonitor(listOf(first, second))
        }
    }

    @Test fun servicesAreAvailableOnlyWhenSelectedProviderContributesThem() = runTest {
        val location = TestProvider(emptySet(), supportedServices = setOf(DeviceService.Location)).apply {
            serviceStates[DeviceService.Location] = ServiceState.Enabled
        }
        val monitor = SelectedDeviceServiceMonitor(listOf(location))
        val emptyMonitor = SelectedDeviceServiceMonitor(emptyList())

        assertEquals(ServiceState.Enabled, monitor.state(DeviceService.Location))
        assertEquals(ServiceState.Unsupported, emptyMonitor.state(DeviceService.Location))
    }
}

private class TestProvider(
    override val supportedPermissions: Set<Permission>,
    override val defaultDependencies: Map<Permission, List<Dependency>> = emptyMap(),
    override val supportedServices: Set<DeviceService> = emptySet(),
    private val splitRequests: Boolean = false,
) : PermissionProvider {
    val statuses = mutableMapOf<Permission, PermissionResult>()
    val configurationErrors = mutableMapOf<Permission, PermissionError>()
    val requestLog = mutableListOf<Set<Permission>>()
    val serviceStates = mutableMapOf<DeviceService, ServiceState>()
    var closed = 0

    override val nativeChanges = MutableSharedFlow<Set<Permission>>(extraBufferCapacity = 8)
    override suspend fun status(permission: Permission): PermissionResult =
        statuses[permission] ?: PermissionResult.NotDetermined

    override fun configurationError(permission: Permission): PermissionError? = configurationErrors[permission]

    override fun partition(permissions: Set<Permission>): List<Set<Permission>> =
        if (splitRequests) permissions.map(::setOf) else listOf(permissions)

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        requestLog += batch
        batch.forEach { statuses[it] = PermissionResult.Granted }
        return batch.associateWith { statuses.getValue(it) }
    }

    override suspend fun serviceState(service: DeviceService): ServiceState =
        serviceStates[service] ?: ServiceState.Unsupported

    override fun serviceChanges(service: DeviceService): Flow<ServiceState> = MutableSharedFlow()

    override fun close() {
        closed++
    }
}