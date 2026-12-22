package dev.permissionkit

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

internal class IosDeviceServiceMonitor : DeviceServiceMonitor {
    override suspend fun state(service: DeviceService): ServiceState = ServiceState.Unsupported

    override fun changes(service: DeviceService): Flow<ServiceState> = emptyFlow()
}
