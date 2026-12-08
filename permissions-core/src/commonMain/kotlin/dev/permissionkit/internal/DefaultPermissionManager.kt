package dev.permissionkit

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal fun createPermissionManager(
    components: PlatformComponents,
    config: PermissionManagerConfig,
    dispatcher: CoroutineDispatcher,
    clock: () -> Long,
): PermissionManager = DefaultPermissionManager(components, config, dispatcher, clock)

internal class DefaultPermissionManager(
    private val components: PlatformComponents,
    private val config: PermissionManagerConfig,
    dispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
) : PermissionManager {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineName("PermissionManager"))
    private val delegate = components.delegate
    private val registry = PermissionStateRegistry()
    private val groupRegistry = PermissionGroupRegistry()
    private val eventDispatcher = PermissionEventDispatcher(config.eventBufferCapacity)
    private val dependencies = delegate.defaultDependencies + config.dependencies
    private val engine = PermissionReconciliationEngine(delegate, registry, groupRegistry, eventDispatcher, clock)
    private val coordinator = PermissionRequestCoordinator(scope, delegate, engine, registry, eventDispatcher, dependencies, clock)
    private val serviceTracker = ServiceStateTracker(components.services, eventDispatcher, clock)
    private val serviceJobs = HashMap<DeviceService, Job>() // only touched from scope coroutines (serial dispatcher)

    override val events: SharedFlow<PermissionEvent> = eventDispatcher.events
    override val states: StateFlow<Map<Permission, PermissionResult>> = registry.states
    override val groupStates: StateFlow<Map<String, GroupState>> = groupRegistry.states
    override val serviceStates: StateFlow<Map<DeviceService, ServiceState>> = serviceTracker.states

    init {
        RequestPlanner.validate(dependencies)
        scope.launch { components.lifecycle.events.collect(::onLifecycle) }
        scope.launch { delegate.nativeChanges.collect { onNativeChange(it) } }
    }

    private suspend fun onLifecycle(event: AppLifecycleEvent) {
        when (event) {
            AppLifecycleEvent.Background -> eventDispatcher.emit(AppEnteredBackground(clock()))
            AppLifecycleEvent.Foreground -> {
                eventDispatcher.emit(AppReturnedToForeground(clock()))
                if (!config.reconcileOnForeground) return
                if (coordinator.nativeRequestInFlight.value) {
                    coordinator.reconcileDeferred.value = true // the request's own reconcile + a post-request pass will cover it
                } else {
                    engine.reconcileAll(ChangeCause.AppForeground)
                    serviceTracker.refresh()
                }
            }
        }
    }

    private suspend fun onNativeChange(changed: Set<Permission>) {
        if (coordinator.nativeRequestInFlight.value) coordinator.reconcileDeferred.value = true
        else engine.reconcileOnly(changed, ChangeCause.NativeCallback)
    }

    override fun register(permissions: Set<Permission>): Job = scope.launch { engine.register(permissions, emptyList()) }
    override fun register(group: PermissionGroup): Job = scope.launch { engine.register(emptySet(), listOf(group)) }
    override fun unregister(permissions: Set<Permission>): Job = scope.launch { engine.unregister(permissions) }
    override fun unregisterGroup(name: String): Job = scope.launch { engine.unregisterGroup(name) }

    override fun monitorServices(services: Set<DeviceService>): Job = scope.launch {
        for (s in services) {
            if (serviceJobs.containsKey(s)) continue
            serviceTracker.start(s)
            serviceJobs[s] = scope.launch { components.services.changes(s).collect { serviceTracker.update(s, it) } }
        }
    }

    override fun stopMonitoringServices(services: Set<DeviceService>): Job = scope.launch {
        for (s in services) { serviceJobs.remove(s)?.cancel(); serviceTracker.stop(s) }
    }

    override fun snapshot(): Map<Permission, PermissionResult> = registry.snapshot()
    override fun observe(permission: Permission): Flow<PermissionResult> =
        registry.states.map { it[permission] }.filterNotNull().distinctUntilChanged()
    override fun observeGroup(name: String): Flow<GroupState> =
        groupRegistry.states.map { it[name] }.filterNotNull().distinctUntilChanged()

    override suspend fun request(permission: Permission): PermissionRequestResult =
        request(setOf(permission), true).results.getValue(permission)

    override suspend fun request(permissions: Set<Permission>, onlyMissing: Boolean): PermissionBatchResult =
        coordinator.request(permissions, onlyMissing)

    override suspend fun request(group: PermissionGroup, includeOptional: Boolean, onlyMissing: Boolean): PermissionBatchResult =
        coordinator.request(if (includeOptional) group.all else group.required, onlyMissing)

    override suspend fun reconcileNow() { engine.reconcileAll(ChangeCause.Manual); serviceTracker.refresh() }
    override fun openSettings(target: SettingsTarget): Boolean = delegate.openSettings(target)

    override fun close() {
        components.close()
        scope.cancel()
    }
}
