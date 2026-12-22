package dev.permissionkit.location

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
import androidx.core.content.ContextCompat.registerReceiver
import dev.permissionkit.DeviceService
import dev.permissionkit.Dependency
import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionKit
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.ServiceState
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.ConcurrentHashMap

actual class LocationPermissionProvider actual constructor() : PermissionProvider {
    private val app = PermissionKit.application()
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)
    private val lastKnown = ConcurrentHashMap<Permission, PermissionResult>()
    private val sdk = Build.VERSION.SDK_INT

    override val supportedPermissions: Set<Permission> = setOf(Permission.FineLocation, Permission.CoarseLocation, Permission.BackgroundLocation)
    override val defaultDependencies: Map<Permission, List<Dependency>> =
        if (sdk >= 29) mapOf(Permission.BackgroundLocation to listOf(Dependency(Permission.FineLocation, Permission.CoarseLocation))) else emptyMap()
    override val supportedServices: Set<DeviceService> = setOf(DeviceService.Location)

    override fun configurationError(permission: Permission): PermissionError? {
        val required = when (permission) {
            Permission.FineLocation -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            Permission.CoarseLocation -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
            Permission.BackgroundLocation -> if (sdk >= 29) listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else emptyList()
            else -> emptyList()
        }
        val declared = app.packageManager.getPackageInfoCompat(app.packageName).requestedPermissions?.toSet().orEmpty()
        val missing = required.filterNot(declared::contains)
        return if (missing.isEmpty()) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: " + missing.joinToString { "<uses-permission android:name=\"$it\"/>" },
        )
    }

    override suspend fun status(permission: Permission): PermissionResult {
        val full = when (permission) {
            Permission.FineLocation -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            Permission.CoarseLocation -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            Permission.BackgroundLocation -> if (sdk >= 29) listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                else listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            else -> emptyList()
        }
        val anyFull = permission != Permission.FineLocation
        if (if (anyFull) full.any(::granted) else full.all(::granted)) {
            return PermissionResult.Granted.also { lastKnown[permission] = it }
        }
        if (permission == Permission.FineLocation && granted(Manifest.permission.ACCESS_COARSE_LOCATION)) return PermissionResult.Limited
        if (!wasAsked(permission)) return PermissionResult.NotDetermined
        val requested = requestPermissions(permission)
        val activity = PermissionKit.currentActivity
        val result = if (activity != null && requested.isNotEmpty() && requested.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }) {
            PermissionResult.Denied
        } else lastKnown[permission]?.takeIf { !it.hasAccess } ?: PermissionResult.PermanentlyDenied
        lastKnown[permission] = result
        return result
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        val manifest = batch.flatMap(::requestPermissions).distinct()
        if (manifest.isNotEmpty()) {
            PermissionKit.requestRuntimePermissions(manifest)
            batch.forEach { prefs.edit().putBoolean("asked.${it.id}", true).apply() }
        }
        return batch.associateWith { status(it) }
    }

    override suspend fun serviceState(service: DeviceService): ServiceState {
        val manager = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return ServiceState.Unsupported
        val enabled = if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
        else manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        return if (enabled) ServiceState.Enabled else ServiceState.Disabled
    }

    override fun serviceChanges(service: DeviceService): Flow<ServiceState> = callbackFlow {
        val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION).apply { addAction(LocationManager.MODE_CHANGED_ACTION) }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                trySend(locationServiceState())
            }
        }
        registerReceiver(app, receiver, filter, RECEIVER_NOT_EXPORTED)
        awaitClose { app.unregisterReceiver(receiver) }
    }

    private fun locationServiceState(): ServiceState {
        val manager = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return ServiceState.Unsupported
        val enabled = if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
        else manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        return if (enabled) ServiceState.Enabled else ServiceState.Disabled
    }

    private fun requestPermissions(permission: Permission): List<String> = when (permission) {
        Permission.FineLocation -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        Permission.CoarseLocation -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
        Permission.BackgroundLocation -> if (sdk >= 29) listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else emptyList()
        else -> emptyList()
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED
    private fun wasAsked(permission: Permission) = prefs.getBoolean("asked.${permission.id}", false)
}

@Suppress("DEPRECATION")
private fun android.content.pm.PackageManager.getPackageInfoCompat(packageName: String) = getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)