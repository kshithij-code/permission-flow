package dev.permissionkit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

internal class FakeDelegate(
    override val defaultDependencies: Map<Permission, List<Dependency>> =
        mapOf(Permission.BackgroundLocation to listOf(Dependency(Permission.FineLocation))),
) : PlatformPermissionDelegate {
    val statuses = mutableMapOf<Permission, PermissionResult>()
    val unsupported = mutableSetOf<Permission>()
    val configErrors = mutableMapOf<Permission, PermissionError>()
    /** What the simulated user answers per permission; default Granted. */
    val userAnswers = mutableMapOf<Permission, PermissionResult>()
    val requestLog = mutableListOf<Set<Permission>>()
    var gate: CompletableDeferred<Unit>? = null
    var failWith: Throwable? = null
    var active = 0
    var maxActive = 0
    val native = MutableSharedFlow<Set<Permission>>(extraBufferCapacity = 8)

    override val nativeChanges: Flow<Set<Permission>> = native
    override fun configurationError(permission: Permission) = configErrors[permission]
    override suspend fun status(permission: Permission) =
        if (permission in unsupported) PermissionResult.Unsupported else statuses[permission] ?: PermissionResult.NotDetermined
    override fun partition(permissions: Set<Permission>) = listOf(permissions)
    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        active++; maxActive = maxOf(maxActive, active)
        try {
            requestLog += batch
            gate?.await()
            failWith?.let { throw it }
            batch.forEach { statuses[it] = userAnswers[it] ?: PermissionResult.Granted }
            return batch.associateWith { statuses.getValue(it) }
        } finally { active-- }
    }
    val openedSettings = mutableListOf<SettingsTarget>()
    override fun openSettings(target: SettingsTarget): Boolean { openedSettings += target; return true }
}

internal class FakeLifecycle : AppLifecycleObserver {
    val flow = MutableSharedFlow<AppLifecycleEvent>(extraBufferCapacity = 8)
    override val events: Flow<AppLifecycleEvent> = flow
}

internal class FakeServices : DeviceServiceMonitor {
    val current = mutableMapOf<DeviceService, ServiceState>()
    private val flows = DeviceService.entries.associateWith { MutableSharedFlow<ServiceState>(extraBufferCapacity = 8) }
    override suspend fun state(service: DeviceService) = current[service] ?: ServiceState.Unsupported
    override fun changes(service: DeviceService): Flow<ServiceState> = flows.getValue(service)
    suspend fun set(service: DeviceService, state: ServiceState) { current[service] = state; flows.getValue(service).emit(state) }
}
