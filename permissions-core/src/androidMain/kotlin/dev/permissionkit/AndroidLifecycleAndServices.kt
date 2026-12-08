package dev.permissionkit

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

/** App-level foreground/background via ProcessLifecycleOwner. Observer is removed when the collector stops. */
internal class AndroidLifecycleObserver : AppLifecycleObserver {
    override val events: Flow<AppLifecycleEvent> = callbackFlow {
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        var skipReplayedStart = false
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                // addObserver() replays the current state; that is not a real "return to foreground".
                if (skipReplayedStart) { skipReplayedStart = false; return }
                trySend(AppLifecycleEvent.Foreground)
            }
            override fun onStop(owner: LifecycleOwner) { trySend(AppLifecycleEvent.Background) }
        }
        withContext(Dispatchers.Main.immediate) {
            skipReplayedStart = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            lifecycle.addObserver(observer)
        }
        awaitClose { Handler(Looper.getMainLooper()).post { lifecycle.removeObserver(observer) } }
    }
}

@SuppressLint("MissingPermission")
internal class AndroidDeviceServiceMonitor(private val app: Application) : DeviceServiceMonitor {
    override suspend fun state(service: DeviceService): ServiceState = when (service) {
        DeviceService.Location -> locationState()
        DeviceService.Bluetooth -> bluetoothState()
        DeviceService.Nfc -> nfcState()
        DeviceService.Camera -> if (cameraIds().isEmpty()) ServiceState.Unsupported else ServiceState.Enabled
    }

    override fun changes(service: DeviceService): Flow<ServiceState> = when (service) {
        DeviceService.Location -> receiverFlow(
            IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION).apply { addAction(LocationManager.MODE_CHANGED_ACTION) }, ::locationState)
        DeviceService.Bluetooth -> receiverFlow(IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ::bluetoothState)
        DeviceService.Nfc -> receiverFlow(IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED), ::nfcState)
        DeviceService.Camera -> cameraFlow()
    }

    private fun locationState(): ServiceState {
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return ServiceState.Unsupported
        val on = if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
        else lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        return if (on) ServiceState.Enabled else ServiceState.Disabled
    }

    private fun bluetoothState(): ServiceState {
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return ServiceState.Unsupported
        return bluetoothServiceState { adapter.isEnabled }
    }

    private fun nfcState(): ServiceState {
        val adapter = NfcAdapter.getDefaultAdapter(app) ?: return ServiceState.Unsupported
        return if (adapter.isEnabled) ServiceState.Enabled else ServiceState.Disabled
    }

    private fun cameraIds(): Set<String> = runCatching {
        (app.getSystemService(Context.CAMERA_SERVICE) as CameraManager).cameraIdList.toSet()
    }.getOrDefault(emptySet())

    private fun receiverFlow(filter: IntentFilter, compute: () -> ServiceState): Flow<ServiceState> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { trySend(compute()) }
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose { app.unregisterReceiver(receiver) }
    }

    /** Camera "availability": Disabled when every camera is currently in use by another client. */
    private fun cameraFlow(): Flow<ServiceState> = callbackFlow {
        val cm = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ids = cameraIds()
        if (ids.isEmpty()) { trySend(ServiceState.Unsupported); awaitClose { }; return@callbackFlow }
        val unavailable = HashSet<String>() // mutated only on the main-looper handler below
        val cb = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(id: String) { unavailable.remove(id); trySend(compute(ids, unavailable)) }
            override fun onCameraUnavailable(id: String) { unavailable.add(id); trySend(compute(ids, unavailable)) }
        }
        cm.registerAvailabilityCallback(cb, Handler(Looper.getMainLooper()))
        awaitClose { cm.unregisterAvailabilityCallback(cb) }
    }

    private fun compute(ids: Set<String>, unavailable: Set<String>) =
        if (unavailable.containsAll(ids)) ServiceState.Disabled else ServiceState.Enabled
}

internal fun bluetoothServiceState(isEnabled: () -> Boolean): ServiceState = try {
    if (isEnabled()) ServiceState.Enabled else ServiceState.Disabled
} catch (_: SecurityException) {
    ServiceState.Unknown
}
