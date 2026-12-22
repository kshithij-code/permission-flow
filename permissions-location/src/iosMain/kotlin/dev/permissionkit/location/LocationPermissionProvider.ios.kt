package dev.permissionkit.location

import dev.permissionkit.DeviceService
import dev.permissionkit.Dependency
import dev.permissionkit.IosOptions
import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionManagerConfig
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import dev.permissionkit.ServiceState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.CLAccuracyAuthorization
import platform.CoreLocation.CLAuthorizationStatus
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusDenied
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLAuthorizationStatusRestricted
import platform.Foundation.NSBundle
import platform.Foundation.NSDictionary
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIDevice
import platform.darwin.NSObject
import kotlin.coroutines.resume

private const val ASKED_ALWAYS = "permissionkit.askedAlways"
private const val PERMISSION_PROMPT_TIMEOUT_MS = 30_000L

actual class LocationPermissionProvider actual constructor() : PermissionProvider {
    private val defaults = NSUserDefaults.standardUserDefaults
    private var options = IosOptions()
    private var bridge: LocationBridge? = null

    override val supportedPermissions: Set<Permission> = setOf(Permission.FineLocation, Permission.CoarseLocation, Permission.BackgroundLocation)
    override val defaultDependencies: Map<Permission, List<Dependency>> =
        mapOf(Permission.BackgroundLocation to listOf(Dependency(Permission.FineLocation, Permission.CoarseLocation)))
    override val supportedServices: Set<DeviceService> = setOf(DeviceService.Location)

    override fun configure(config: PermissionManagerConfig) {
        options = config.ios
    }

    override val nativeChanges: Flow<Set<Permission>> = flow {
        emitAll(locationBridge().changes.map {
            setOf(Permission.FineLocation, Permission.CoarseLocation, Permission.BackgroundLocation)
        })
    }

    override fun configurationError(permission: Permission): PermissionError? {
        val keys = when (permission) {
            Permission.FineLocation, Permission.CoarseLocation -> listOf("NSLocationWhenInUseUsageDescription")
            Permission.BackgroundLocation -> listOf("NSLocationWhenInUseUsageDescription", "NSLocationAlwaysAndWhenInUseUsageDescription")
            else -> emptyList()
        }
        val missing = keys.filter { NSBundle.mainBundle.objectForInfoDictionaryKey(it) == null }.toMutableList()
        val purpose = options.preciseLocationPurposeKey
        if (permission == Permission.FineLocation && iosMajorVersion() >= 14 && purpose != null) {
            val entries = NSBundle.mainBundle.objectForInfoDictionaryKey("NSLocationTemporaryUsageDescriptionDictionary") as? NSDictionary
            if (entries?.objectForKey(purpose) == null) missing += "NSLocationTemporaryUsageDescriptionDictionary[$purpose]"
        }
        return if (missing.isEmpty()) null else PermissionError(
            PermissionErrorKind.MissingInfoPlistKey,
            "Add to Info.plist: ${missing.joinToString()}",
        )
    }

    override suspend fun status(permission: Permission): PermissionResult {
        val manager = locationBridge().manager
        fun authorized(): PermissionResult = if (
            permission == Permission.FineLocation && iosMajorVersion() >= 14 &&
            manager.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationReducedAccuracy
        ) PermissionResult.Limited else PermissionResult.Granted

        return when (manager.authorizationStatus) {
            kCLAuthorizationStatusNotDetermined -> PermissionResult.NotDetermined
            kCLAuthorizationStatusRestricted -> PermissionResult.Restricted
            kCLAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
            kCLAuthorizationStatusAuthorizedAlways -> authorized()
            kCLAuthorizationStatusAuthorizedWhenInUse -> when {
                permission != Permission.BackgroundLocation -> authorized()
                defaults.boolForKey(ASKED_ALWAYS) -> PermissionResult.PermanentlyDenied
                else -> PermissionResult.NotDetermined
            }
            else -> PermissionResult.NotDetermined
        }
    }

    override fun partition(permissions: Set<Permission>): List<Set<Permission>> = listOf(permissions)

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        requestLocation(batch)
        return batch.associateWith { status(it) }
    }

    private suspend fun requestLocation(batch: Set<Permission>) {
        val bridge = locationBridge()
        val manager = bridge.manager
        val wantsAlways = Permission.BackgroundLocation in batch
        val before = manager.authorizationStatus
        val canPrompt = if (wantsAlways) {
            before == kCLAuthorizationStatusNotDetermined || before == kCLAuthorizationStatusAuthorizedWhenInUse
        } else before == kCLAuthorizationStatusNotDetermined
        if (canPrompt) {
            withContext(Dispatchers.Main) {
                if (wantsAlways) {
                    defaults.setBool(true, forKey = ASKED_ALWAYS)
                    manager.requestAlwaysAuthorization()
                } else manager.requestWhenInUseAuthorization()
            }
            withTimeoutOrNull(PERMISSION_PROMPT_TIMEOUT_MS) { bridge.changes.first { manager.authorizationStatus != before } }
        }

        val purpose = options.preciseLocationPurposeKey
        if (
            iosMajorVersion() >= 14 && Permission.FineLocation in batch && purpose != null &&
            manager.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationReducedAccuracy &&
            (manager.authorizationStatus == kCLAuthorizationStatusAuthorizedWhenInUse || manager.authorizationStatus == kCLAuthorizationStatusAuthorizedAlways)
        ) {
            suspendCancellableCoroutine<Unit> { continuation ->
                manager.requestTemporaryFullAccuracyAuthorizationWithPurposeKey(purpose) { if (continuation.isActive) continuation.resume(Unit) }
            }
        }
    }

    override suspend fun serviceState(service: DeviceService): ServiceState =
        if (CLLocationManager.locationServicesEnabled()) ServiceState.Enabled else ServiceState.Disabled

    override fun serviceChanges(service: DeviceService): Flow<ServiceState> = flow {
        emitAll(locationBridge().changes.map { serviceState(service) })
    }

    override fun close() {
        bridge?.manager?.delegate = null
        bridge = null
    }

    private suspend fun locationBridge(): LocationBridge {
        bridge?.let { return it }
        return withContext(Dispatchers.Main) { bridge ?: LocationBridge().also { bridge = it } }
    }

    private fun iosMajorVersion(): Int = UIDevice.currentDevice.systemVersion.substringBefore('.').toIntOrNull() ?: 0
}

private class LocationBridge : NSObject(), CLLocationManagerDelegateProtocol {
    val manager = CLLocationManager()
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 16)

    init { manager.delegate = this }

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
        changes.tryEmit(Unit)
    }
}