package dev.permissionkit

import android.annotation.SuppressLint
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import kotlinx.coroutines.flow.emptyFlow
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
        DeviceService.Location -> ServiceState.Unsupported
        DeviceService.Bluetooth -> ServiceState.Unsupported
        DeviceService.Nfc -> nfcState()
        DeviceService.Camera -> ServiceState.Unsupported
    }

    override fun changes(service: DeviceService): Flow<ServiceState> = when (service) {
        DeviceService.Location -> emptyFlow()
        DeviceService.Bluetooth -> emptyFlow()
        DeviceService.Nfc -> receiverFlow(IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED), ::nfcState)
        DeviceService.Camera -> emptyFlow()
    }



    private fun nfcState(): ServiceState {
        val adapter = NfcAdapter.getDefaultAdapter(app) ?: return ServiceState.Unsupported
        return if (adapter.isEnabled) ServiceState.Enabled else ServiceState.Disabled
    }


    private fun receiverFlow(filter: IntentFilter, compute: () -> ServiceState): Flow<ServiceState> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { trySend(compute()) }
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose { app.unregisterReceiver(receiver) }
    }

}
