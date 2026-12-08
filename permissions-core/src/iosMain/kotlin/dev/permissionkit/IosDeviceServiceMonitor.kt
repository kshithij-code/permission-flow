package dev.permissionkit

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.CoreBluetooth.CBManager
import platform.CoreBluetooth.CBManagerAuthorizationNotDetermined
import platform.CoreLocation.CLLocationManager

internal class IosDeviceServiceMonitor(private val bridges: IosNativeBridges) : DeviceServiceMonitor {
    override suspend fun state(service: DeviceService): ServiceState = when (service) {
        DeviceService.Location -> if (CLLocationManager.locationServicesEnabled()) ServiceState.Enabled else ServiceState.Disabled
        DeviceService.Bluetooth -> bluetoothState()
        DeviceService.Nfc -> ServiceState.Unsupported // no public API for the NFC radio state on iOS
        DeviceService.Camera ->
            if (AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) != null) ServiceState.Enabled else ServiceState.Unsupported
    }

    override fun changes(service: DeviceService): Flow<ServiceState> = when (service) {
        DeviceService.Location -> flow { emitAll(bridges.location().changes.map { state(DeviceService.Location) }) }
        DeviceService.Bluetooth -> flow {
            val b = bridges.bluetooth()
            if (CBManager.authorization != CBManagerAuthorizationNotDetermined) b.start()
            emitAll(b.serviceState)
        }
        else -> emptyFlow()
    }

    private suspend fun bluetoothState(): ServiceState {
        // Never instantiate the manager before authorization is decided: that would pop the permission prompt.
        if (CBManager.authorization == CBManagerAuthorizationNotDetermined) return ServiceState.Unknown
        val b = bridges.bluetooth()
        b.start()
        return withTimeoutOrNull(1000) { b.serviceState.first { it != ServiceState.Unknown } } ?: ServiceState.Unknown
    }
}
