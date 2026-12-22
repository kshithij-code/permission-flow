package dev.permissionkit.bluetooth

import dev.permissionkit.DeviceService
import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.ServiceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreBluetooth.*
import platform.Foundation.NSBundle
import platform.darwin.NSObject
import kotlin.coroutines.resume

private const val BLUETOOTH_AUTHORIZATION_TIMEOUT_MS = 30_000L

actual class BluetoothPermissionProvider actual constructor() : PermissionProvider {
    private var bridge: BluetoothBridge? = null

    override val supportedPermissions: Set<Permission> = setOf(
        Permission.BluetoothScan,
        Permission.BluetoothConnect,
        Permission.BluetoothAdvertise,
    )
    override val supportedServices: Set<DeviceService> = setOf(DeviceService.Bluetooth)

    override val nativeChanges: Flow<Set<Permission>> = flow {
        val bluetooth = bluetoothBridge()
        if (CBManager.authorization != CBManagerAuthorizationNotDetermined) bluetooth.start()
        emitAll(bluetooth.updates.map { supportedPermissions })
    }

    override fun configurationError(permission: Permission): PermissionError? =
        if (NSBundle.mainBundle.objectForInfoDictionaryKey("NSBluetoothAlwaysUsageDescription") == null) {
            PermissionError(PermissionErrorKind.MissingInfoPlistKey, "Add NSBluetoothAlwaysUsageDescription to the host app's Info.plist")
        } else null

    override suspend fun status(permission: Permission): PermissionResult = when (CBManager.authorization) {
        CBManagerAuthorizationAllowedAlways -> PermissionResult.Granted
        CBManagerAuthorizationDenied -> PermissionResult.PermanentlyDenied
        CBManagerAuthorizationRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (CBManager.authorization == CBManagerAuthorizationNotDetermined) {
            val bluetooth = bluetoothBridge()
            bluetooth.start()
            withTimeoutOrNull(BLUETOOTH_AUTHORIZATION_TIMEOUT_MS) {
                bluetooth.updates.first { CBManager.authorization != CBManagerAuthorizationNotDetermined }
            }
        }
        return batch.associateWith { status(it) }
    }

    override suspend fun serviceState(service: DeviceService): ServiceState {
        if (CBManager.authorization == CBManagerAuthorizationNotDetermined) return ServiceState.Unknown
        val bluetooth = bluetoothBridge()
        bluetooth.start()
        return withTimeoutOrNull(1_000) { bluetooth.serviceState.first { it != ServiceState.Unknown } } ?: ServiceState.Unknown
    }

    override fun serviceChanges(service: DeviceService): Flow<ServiceState> = flow {
        val bluetooth = bluetoothBridge()
        if (CBManager.authorization != CBManagerAuthorizationNotDetermined) bluetooth.start()
        emitAll(bluetooth.serviceState)
    }

    override fun close() {
        bridge?.stop()
        bridge = null
    }

    private suspend fun bluetoothBridge(): BluetoothBridge {
        bridge?.let { return it }
        return withContext(Dispatchers.Main) { bridge ?: BluetoothBridge().also { bridge = it } }
    }
}

private class BluetoothBridge : NSObject(), CBCentralManagerDelegateProtocol {
    private val _serviceState = kotlinx.coroutines.flow.MutableStateFlow(ServiceState.Unknown)
    val serviceState: kotlinx.coroutines.flow.StateFlow<ServiceState> = _serviceState
    private val _updates = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val updates: kotlinx.coroutines.flow.SharedFlow<Unit> = _updates
    private var central: CBCentralManager? = null

    fun start() {
        if (central != null) return
        central = CBCentralManager(delegate = this, queue = null, options = mapOf<Any?, Any?>(CBCentralManagerOptionShowPowerAlertKey to false))
    }

    fun stop() {
        central?.delegate = null
        central = null
    }

    override fun centralManagerDidUpdateState(central: CBCentralManager) {
        _serviceState.value = when (central.state) {
            CBManagerStatePoweredOn -> ServiceState.Enabled
            CBManagerStatePoweredOff -> ServiceState.Disabled
            CBManagerStateUnsupported -> ServiceState.Unsupported
            else -> ServiceState.Unknown
        }
        _updates.tryEmit(Unit)
    }
}