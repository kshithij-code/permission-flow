package dev.permissionkit.bluetooth

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
import androidx.core.content.ContextCompat.registerReceiver
import dev.permissionkit.DeviceService
import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionKit
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.ServiceState
import dev.permissionkit.SettingsTarget
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

actual class BluetoothPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)
    private val sdk = Build.VERSION.SDK_INT

    override val supportedPermissions: Set<Permission> = setOf(
        Permission.BluetoothScan,
        Permission.BluetoothConnect,
        Permission.BluetoothAdvertise,
    )
    override val supportedServices: Set<DeviceService> = setOf(DeviceService.Bluetooth)

    override fun configurationError(permission: Permission): PermissionError? {
        val required = requestedPermissions(permission)
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        val missing = required.filterNot(declared::contains)
        return if (missing.isEmpty()) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: " + missing.joinToString { "<uses-permission android:name=\"$it\"/>" },
        )
    }

    override suspend fun status(permission: Permission): PermissionResult {
        val requested = requestedPermissions(permission)
        if (requested.isEmpty() || requested.all(::granted)) return PermissionResult.Granted
        if (!prefs.getBoolean("asked.${permission.id}", false)) return PermissionResult.NotDetermined
        val activity = PermissionKit.currentActivity
        return if (activity != null && requested.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }) {
            PermissionResult.Denied
        } else PermissionResult.PermanentlyDenied
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        val requested = batch.flatMap(::requestedPermissions).distinct()
        if (requested.isNotEmpty()) {
            PermissionKit.requestRuntimePermissions(requested)
            batch.forEach { prefs.edit().putBoolean("asked.${it.id}", true).apply() }
        }
        return batch.associateWith { status(it) }
    }

    override suspend fun serviceState(service: DeviceService): ServiceState {
        if (sdk >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT)) return ServiceState.Unknown
        val adapter = bluetoothAdapter() ?: return ServiceState.Unsupported
        return runCatching { if (adapter.isEnabled) ServiceState.Enabled else ServiceState.Disabled }.getOrElse { ServiceState.Unknown }
    }

    override fun serviceChanges(service: DeviceService): Flow<ServiceState> = callbackFlow {
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                trySend(
                    when (intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                        BluetoothAdapter.STATE_ON -> ServiceState.Enabled
                        BluetoothAdapter.STATE_OFF -> ServiceState.Disabled
                        BluetoothAdapter.ERROR -> ServiceState.Unknown
                        else -> ServiceState.Unknown
                    },
                )
            }
        }
        registerReceiver(app, receiver, filter, RECEIVER_NOT_EXPORTED)
        trySend(serviceState(DeviceService.Bluetooth))
        awaitClose { app.unregisterReceiver(receiver) }
    }

    override fun openSettings(target: SettingsTarget): Boolean {
        if (target !is SettingsTarget.ForService || target.service != DeviceService.Bluetooth) return false
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { app.startActivity(intent) }.isSuccess
    }

    private fun requestedPermissions(permission: Permission): List<String> = when {
        sdk >= 31 -> when (permission) {
            Permission.BluetoothScan -> listOf(Manifest.permission.BLUETOOTH_SCAN)
            Permission.BluetoothConnect -> listOf(Manifest.permission.BLUETOOTH_CONNECT)
            Permission.BluetoothAdvertise -> listOf(Manifest.permission.BLUETOOTH_ADVERTISE)
            else -> emptyList()
        }
        permission == Permission.BluetoothScan -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        else -> emptyList()
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothAdapter(): BluetoothAdapter? =
        (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)