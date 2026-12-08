package dev.permissionkit

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Device-service state. Events fire only for known->known changes; Unknown->known resolves silently. */
internal class ServiceStateTracker(
    private val monitor: DeviceServiceMonitor,
    private val events: PermissionEventDispatcher,
    private val clock: () -> Long,
) {
    private val mutex = Mutex()
    private val _states = MutableStateFlow<Map<DeviceService, ServiceState>>(emptyMap())
    val states: StateFlow<Map<DeviceService, ServiceState>> = _states.asStateFlow()

    suspend fun start(service: DeviceService) {
        val initial = monitor.state(service)
        mutex.withLock { if (service !in _states.value) _states.value = _states.value + (service to initial) }
    }

    suspend fun stop(service: DeviceService) = mutex.withLock { _states.value = _states.value - service }

    suspend fun update(service: DeviceService, new: ServiceState) {
        mutex.withLock {
            val old = _states.value[service] ?: return
            if (old == new) return
            _states.value = _states.value + (service to new)
            if (old.isKnown && new.isKnown) {
                events.emit(if (new == ServiceState.Enabled) DeviceServiceEnabled(service, clock()) else DeviceServiceDisabled(service, clock()))
            }
        }
    }

    suspend fun refresh() {
        for (s in _states.value.keys) update(s, monitor.state(s))
    }
}
