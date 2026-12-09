package dev.permissionkit

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerOptionShowPowerAlertKey
import platform.CoreBluetooth.CBManagerStatePoweredOff
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBManagerStateUnsupported
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.darwin.NSObject

/** CLLocationManager must be created on the main thread or its delegate callbacks never fire. */
internal class LocationBridge : NSObject(), CLLocationManagerDelegateProtocol {
    val manager = CLLocationManager()
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val changes: SharedFlow<Unit> = _changes
    init { manager.delegate = this } // delegate is weak in ObjC: this bridge is retained by IosNativeBridges

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) { _changes.tryEmit(Unit) }
}

/** Created lazily, and only when allowed: instantiating CBCentralManager while undetermined triggers the permission prompt. */
internal class BluetoothBridge : NSObject(), CBCentralManagerDelegateProtocol {
    private val _serviceState = MutableStateFlow(ServiceState.Unknown)
    val serviceState: StateFlow<ServiceState> = _serviceState.asStateFlow()
    private val _updates = MutableSharedFlow<Unit>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val updates: SharedFlow<Unit> = _updates
    private var central: CBCentralManager? = null

    fun start() {
        if (central != null) return
        central = CBCentralManager(delegate = this, queue = null, options = mapOf<Any?, Any?>(CBCentralManagerOptionShowPowerAlertKey to false))
    }
    fun stop() { central?.delegate = null; central = null }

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

/** Per-manager holder (no process-wide singletons). */
internal class IosNativeBridges {
    private val mutex = Mutex()
    private var location: LocationBridge? = null
    private var bluetooth: BluetoothBridge? = null

    suspend fun location(): LocationBridge = mutex.withLock {
        location ?: withContext(Dispatchers.Main) { LocationBridge() }.also { location = it }
    }
    suspend fun bluetooth(): BluetoothBridge = mutex.withLock {
        bluetooth ?: BluetoothBridge().also { bluetooth = it }
    }
    fun close() {
        location?.manager?.delegate = null; location = null
        bluetooth?.stop(); bluetooth = null
    }
}

/**
 * Foreground/background come from WillEnterForeground/DidEnterBackground (NOT Active/Resign, which also fire for
 * system alerts). Active/Resign feed [isActive], used to detect when a system permission alert is up.
 */
internal class IosAppStateObserver : AppLifecycleObserver {
    private val _isActive = MutableStateFlow(true)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()
    private val _events = MutableSharedFlow<AppLifecycleEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<AppLifecycleEvent> = _events

    private val center = NSNotificationCenter.defaultCenter
    private val tokens: List<Any> = listOf(
        observe(UIApplicationWillEnterForegroundNotification) { _events.tryEmit(AppLifecycleEvent.Foreground) },
        observe(UIApplicationDidEnterBackgroundNotification) { _events.tryEmit(AppLifecycleEvent.Background) },
        observe(UIApplicationDidBecomeActiveNotification) { _isActive.value = true },
        observe(UIApplicationWillResignActiveNotification) { _isActive.value = false },
    )

    private fun observe(name: String?, block: () -> Unit): Any =
        center.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> block() }

    fun close() { tokens.forEach { center.removeObserver(it) } }
}
