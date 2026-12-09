package dev.permissionkit

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.AVFoundation.*
import platform.Contacts.*
import platform.CoreBluetooth.*
import platform.CoreLocation.*
import platform.CoreMotion.*
import platform.EventKit.*
import platform.Foundation.*
import platform.Photos.*
import platform.Speech.*
import platform.UIKit.UIDevice
import platform.UserNotifications.*
import kotlin.coroutines.resume

private const val PROMPT_APPEAR_TIMEOUT_MS = 1200L
private const val SETTLE_MS = 600L
private const val BLUETOOTH_AUTHORIZATION_TIMEOUT_MS = 30_000L
private const val ASKED_ALWAYS = "permissionkit.askedAlways"

internal fun iosMajorVersion(): Int = UIDevice.currentDevice.systemVersion.substringBefore('.').toIntOrNull() ?: 0

internal class IosPermissionDelegate(
    private val options: IosOptions,
    private val appState: IosAppStateObserver,
    private val bridges: IosNativeBridges,
) : PlatformPermissionDelegate {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val contactStore = CNContactStore()
    private val eventStore = EKEventStore()
    private val motionManager = CMMotionActivityManager()

    // iOS has a single location authorization: "Always" is an upgrade of "When in use".
    override val defaultDependencies: Map<Permission, List<Dependency>> =
        mapOf(Permission.BackgroundLocation to listOf(Dependency(Permission.FineLocation, Permission.CoarseLocation)))

    override val nativeChanges: Flow<Set<Permission>> = flow {
        val bridge = bridges.location()
        bridge.changes.map { setOf(Permission.FineLocation, Permission.CoarseLocation, Permission.BackgroundLocation) }.collect { emit(it) }
    }

    // ---------------------------------------------------------------- configuration
    override fun configurationError(permission: Permission): PermissionError? {
        val keys = when (permission) {
            Permission.FineLocation, Permission.CoarseLocation -> listOf("NSLocationWhenInUseUsageDescription")
            Permission.BackgroundLocation -> listOf("NSLocationWhenInUseUsageDescription", "NSLocationAlwaysAndWhenInUseUsageDescription")
            Permission.Camera -> listOf("NSCameraUsageDescription")
            Permission.Microphone -> listOf("NSMicrophoneUsageDescription")
            Permission.Photos, Permission.Videos -> listOf("NSPhotoLibraryUsageDescription")
            Permission.Contacts -> listOf("NSContactsUsageDescription")
            Permission.Calendar -> listOf(if (iosMajorVersion() >= 17) "NSCalendarsFullAccessUsageDescription" else "NSCalendarsUsageDescription")
            Permission.Speech -> listOf("NSSpeechRecognitionUsageDescription")
            Permission.Motion -> listOf("NSMotionUsageDescription")
            Permission.BluetoothScan, Permission.BluetoothConnect, Permission.BluetoothAdvertise -> listOf("NSBluetoothAlwaysUsageDescription")
            else -> emptyList()
        }
        // Requesting without the key CRASHES the app on iOS, so this check gates every native request.
        val missing = keys.filter { NSBundle.mainBundle.objectForInfoDictionaryKey(it) == null }.toMutableList()
        val purpose = options.preciseLocationPurposeKey
        if (permission == Permission.FineLocation && iosMajorVersion() >= 14 && purpose != null) {
            val descriptions = NSBundle.mainBundle.objectForInfoDictionaryKey("NSLocationTemporaryUsageDescriptionDictionary") as? NSDictionary
            if (descriptions?.objectForKey(purpose) == null) {
                missing += "NSLocationTemporaryUsageDescriptionDictionary[$purpose]"
            }
        }
        return if (missing.isEmpty()) null
        else PermissionError(PermissionErrorKind.MissingInfoPlistKey, "Add to Info.plist: ${missing.joinToString()}")
    }

    // ---------------------------------------------------------------- status
    override suspend fun status(permission: Permission): PermissionResult = when (permission) {
        Permission.FineLocation, Permission.CoarseLocation, Permission.BackgroundLocation -> locationStatus(permission)
        Permission.Camera -> avStatus(AVMediaTypeVideo)
        Permission.Microphone -> avStatus(AVMediaTypeAudio)
        Permission.Notifications -> notificationStatus()
        Permission.Photos, Permission.Videos -> photosStatus()
        Permission.Contacts -> contactsStatus()
        Permission.Calendar -> calendarStatus()
        Permission.Speech -> speechStatus()
        Permission.Motion -> motionStatus()
        Permission.BluetoothScan, Permission.BluetoothConnect, Permission.BluetoothAdvertise -> bluetoothStatus()
        Permission.AudioMedia, Permission.SystemAlertWindow, Permission.ScheduleExactAlarms, Permission.ManageAllFiles ->
            PermissionResult.Unsupported
    }

    private suspend fun locationStatus(p: Permission): PermissionResult {
        val m = bridges.location().manager
        fun authorized(): PermissionResult =
            if (p == Permission.FineLocation && iosMajorVersion() >= 14 && m.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationReducedAccuracy) PermissionResult.Limited
            else PermissionResult.Granted
        return when (m.authorizationStatus) {
            kCLAuthorizationStatusNotDetermined -> PermissionResult.NotDetermined
            kCLAuthorizationStatusRestricted -> PermissionResult.Restricted
            kCLAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
            kCLAuthorizationStatusAuthorizedAlways -> authorized()
            kCLAuthorizationStatusAuthorizedWhenInUse ->
                if (p != Permission.BackgroundLocation) authorized()
                // iOS offers the "Always" upgrade prompt only once; if we asked and it's still WhenInUse, it is final.
                else if (defaults.boolForKey(ASKED_ALWAYS)) PermissionResult.PermanentlyDenied else PermissionResult.NotDetermined
            else -> PermissionResult.NotDetermined
        }
    }

    private fun avStatus(type: String?): PermissionResult = when (AVCaptureDevice.authorizationStatusForMediaType(type)) {
        AVAuthorizationStatusAuthorized -> PermissionResult.Granted
        AVAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        AVAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    private suspend fun notificationStatus(): PermissionResult = suspendCancellableCoroutine { c ->
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { s ->
            val r = when (s?.authorizationStatus) {
                UNAuthorizationStatusAuthorized, UNAuthorizationStatusEphemeral -> PermissionResult.Granted
                UNAuthorizationStatusProvisional -> PermissionResult.Limited // delivered quietly
                UNAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
                else -> PermissionResult.NotDetermined
            }
            if (c.isActive) c.resume(r)
        }
    }

    private fun photosStatus(): PermissionResult = when (
        if (iosMajorVersion() >= 14) PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelReadWrite)
        else PHPhotoLibrary.authorizationStatus()
    ) {
        PHAuthorizationStatusAuthorized -> PermissionResult.Granted
        PHAuthorizationStatusLimited -> PermissionResult.Limited
        PHAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        PHAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    private fun contactsStatus(): PermissionResult = when (CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)) {
        CNAuthorizationStatusAuthorized -> PermissionResult.Granted
        4L -> PermissionResult.Limited // CNAuthorizationStatusLimited (iOS 18)
        CNAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        CNAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    private fun calendarStatus(): PermissionResult = when (EKEventStore.authorizationStatusForEntityType(
        EKEntityType.EKEntityTypeEvent)) {
        EKAuthorizationStatusAuthorized -> PermissionResult.Granted // == FullAccess on iOS 17+
        4L -> PermissionResult.Limited // EKAuthorizationStatusWriteOnly
        EKAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        EKAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    private fun speechStatus(): PermissionResult = when (SFSpeechRecognizer.authorizationStatus()) {
        SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusAuthorized -> PermissionResult.Granted
        SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    private fun motionStatus(): PermissionResult {
        if (!CMMotionActivityManager.isActivityAvailable()) return PermissionResult.Unsupported
        return when (CMMotionActivityManager.authorizationStatus()) {
            CMAuthorizationStatusAuthorized -> PermissionResult.Granted
            CMAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
            CMAuthorizationStatusRestricted -> PermissionResult.Restricted
            else -> PermissionResult.NotDetermined
        }
    }

    private fun bluetoothStatus(): PermissionResult = when (CBManager.authorization) {
        CBManagerAuthorizationAllowedAlways -> PermissionResult.Granted
        CBManagerAuthorizationDenied -> PermissionResult.PermanentlyDenied
        CBManagerAuthorizationRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    // ---------------------------------------------------------------- requests
    /** iOS authorizations are per-framework: permissions sharing one native authorization are requested together. */
    override fun partition(permissions: Set<Permission>): List<Set<Permission>> = permissions.groupBy(::nativeKey).values.map { it.toSet() }

    private fun nativeKey(p: Permission): String = when (p) {
        Permission.FineLocation, Permission.CoarseLocation, Permission.BackgroundLocation -> "location"
        Permission.Photos, Permission.Videos -> "photos"
        Permission.BluetoothScan, Permission.BluetoothConnect, Permission.BluetoothAdvertise -> "bluetooth"
        else -> p.id
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        val first = batch.first()
        when (nativeKey(first)) {
            "location" -> requestLocation(batch)
            "photos" -> requestPhotos()
            "bluetooth" -> requestBluetooth()
            else -> when (first) {
                Permission.Camera -> requestAv(AVMediaTypeVideo)
                Permission.Microphone -> requestAv(AVMediaTypeAudio)
                Permission.Notifications -> requestNotifications()
                Permission.Contacts -> requestContacts()
                Permission.Calendar -> requestCalendar()
                Permission.Speech -> requestSpeech()
                Permission.Motion -> requestMotion()
                else -> Unit // unsupported on iOS: nothing to ask
            }
        }
        return batch.associateWith { status(it) }
    }

    /**
     * Subscribes to Active/Resign BEFORE triggering the request, then waits for the system alert to appear
     * (app resigns active) and be dismissed (becomes active). If no alert appears within the timeout, the system
     * had nothing to ask (already decided) and we return immediately instead of hanging.
     */
    private suspend fun awaitSystemPrompt(trigger: suspend () -> Unit) = coroutineScope {
        val resigned = async(start = CoroutineStart.UNDISPATCHED) { appState.isActive.first { !it } }
        trigger()
        val shown = withTimeoutOrNull(PROMPT_APPEAR_TIMEOUT_MS) { resigned.await() } != null
        if (shown) appState.isActive.first { it } else resigned.cancel()
    }

    private suspend fun requestLocation(batch: Set<Permission>) {
        val bridge = bridges.location()
        val m = bridge.manager
        val wantsAlways = Permission.BackgroundLocation in batch
        val before = m.authorizationStatus
        val canPrompt = if (wantsAlways) before == kCLAuthorizationStatusNotDetermined || before == kCLAuthorizationStatusAuthorizedWhenInUse
        else before == kCLAuthorizationStatusNotDetermined
        if (canPrompt) {
            awaitSystemPrompt {
                withContext(Dispatchers.Main) {
                    if (wantsAlways) { defaults.setBool(true, forKey = ASKED_ALWAYS); m.requestAlwaysAuthorization() }
                    else m.requestWhenInUseAuthorization()
                }
            }
            if (m.authorizationStatus == before) {
                withTimeoutOrNull(SETTLE_MS) { bridge.changes.first { m.authorizationStatus != before } }
            }
        }
        val purpose = options.preciseLocationPurposeKey
        if (iosMajorVersion() >= 14 && Permission.FineLocation in batch && purpose != null &&
            m.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationReducedAccuracy &&
            (m.authorizationStatus == kCLAuthorizationStatusAuthorizedWhenInUse || m.authorizationStatus == kCLAuthorizationStatusAuthorizedAlways)
        ) {
            suspendCancellableCoroutine<Unit> { c ->
                m.requestTemporaryFullAccuracyAuthorizationWithPurposeKey(purpose) { _ -> if (c.isActive) c.resume(Unit) }
            }
        }
    }

    private suspend fun requestAv(type: String?) = suspendCancellableCoroutine<Unit> { c ->
        AVCaptureDevice.requestAccessForMediaType(type) { _ -> if (c.isActive) c.resume(Unit) }
    }

    private suspend fun requestPhotos() = suspendCancellableCoroutine<Unit> { c ->
        if (iosMajorVersion() >= 14) {
            PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelReadWrite) { _ -> if (c.isActive) c.resume(Unit) }
        } else {
            PHPhotoLibrary.requestAuthorization { _ -> if (c.isActive) c.resume(Unit) }
        }
    }

    private suspend fun requestNotifications() = suspendCancellableCoroutine<Unit> { c ->
        var bits = 0uL
        if (IosNotificationOption.Alert in options.notificationOptions) bits = bits or UNAuthorizationOptionAlert
        if (IosNotificationOption.Badge in options.notificationOptions) bits = bits or UNAuthorizationOptionBadge
        if (IosNotificationOption.Sound in options.notificationOptions) bits = bits or UNAuthorizationOptionSound
        UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(bits) { _, _ -> if (c.isActive) c.resume(Unit) }
    }

    private suspend fun requestContacts() = suspendCancellableCoroutine<Unit> { c ->
        contactStore.requestAccessForEntityType(CNEntityType.CNEntityTypeContacts) { _, _ -> if (c.isActive) c.resume(Unit) }
    }

    private suspend fun requestCalendar() = suspendCancellableCoroutine<Unit> { c ->
        if (iosMajorVersion() >= 17) {
            eventStore.requestFullAccessToEventsWithCompletion { _, _ -> if (c.isActive) c.resume(Unit) }
        } else {
            eventStore.requestAccessToEntityType(EKEntityType.EKEntityTypeEvent) { _, _ -> if (c.isActive) c.resume(Unit) }
        }
    }

    private suspend fun requestSpeech() = suspendCancellableCoroutine<Unit> { c ->
        SFSpeechRecognizer.requestAuthorization { _ -> if (c.isActive) c.resume(Unit) }
    }

    /** CoreMotion has no request API: the first activity query triggers the prompt. */
    private suspend fun requestMotion() = suspendCancellableCoroutine<Unit> { c ->
        if (!CMMotionActivityManager.isActivityAvailable()) { c.resume(Unit); return@suspendCancellableCoroutine }
        val now = NSDate()
        motionManager.queryActivityStartingFromDate(now, now, NSOperationQueue.mainQueue) { _, _ -> if (c.isActive) c.resume(Unit) }
    }

    private suspend fun requestBluetooth() {
        val bridge = bridges.bluetooth()
        if (CBManager.authorization != CBManagerAuthorizationNotDetermined) return
        bridge.start() // creating the central manager is what raises the prompt
        awaitBluetoothAuthorizationDecision(
            timeoutMillis = BLUETOOTH_AUTHORIZATION_TIMEOUT_MS,
            isDecided = { CBManager.authorization != CBManagerAuthorizationNotDetermined },
            updates = bridge.updates,
        )
    }

    override fun openSettings(target: SettingsTarget): Boolean {
        val urlString: String? = when (target) {
            SettingsTarget.App -> platform.UIKit.UIApplicationOpenSettingsURLString
            SettingsTarget.Notifications -> notificationSettingsUrl()
            is SettingsTarget.ForPermission ->
                if (target.permission == Permission.Notifications) notificationSettingsUrl() else platform.UIKit.UIApplicationOpenSettingsURLString
            // No public deep link to Location Services / Bluetooth toggles (private App-Prefs URLs get apps rejected).
            is SettingsTarget.ForService -> null
        }
        val url = urlString?.let { NSURL.URLWithString(it) } ?: return false
        platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) {
            platform.UIKit.UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any?>(), null)
        }
        return true
    }

    private fun notificationSettingsUrl(): String? =
        if (iosMajorVersion() >= 16) platform.UIKit.UIApplicationOpenNotificationSettingsURLString
        else platform.UIKit.UIApplicationOpenSettingsURLString
}

internal suspend fun awaitBluetoothAuthorizationDecision(
    timeoutMillis: Long,
    isDecided: () -> Boolean,
    updates: Flow<Unit>,
): Boolean = withTimeoutOrNull(timeoutMillis) {
    while (!isDecided()) updates.first()
    true
} ?: false
