package dev.permissionkit

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

internal class AndroidPermissionDelegate(
    private val app: Application,
    private val activities: ActivityTracker,
    private val sdk: Int = Build.VERSION.SDK_INT,
) : PlatformPermissionDelegate {
    private val prefs = app.getSharedPreferences("permissionkit_state", Context.MODE_PRIVATE)
    private val lastKnown = java.util.concurrent.ConcurrentHashMap<Permission, PermissionResult>()
    private val keys = AtomicInteger()

    override val defaultDependencies: Map<Permission, List<Dependency>> =
        if (sdk >= 29) mapOf(Permission.BackgroundLocation to listOf(Dependency(Permission.FineLocation, Permission.CoarseLocation)))
        else emptyMap() // before API 29 background access is implied by foreground access

    override val nativeChanges: Flow<Set<Permission>> = emptyFlow() // Android offers no change callback; lifecycle reconciliation covers it

    private val declared: Set<String> by lazy {
        val pm = app.packageManager
        val info = if (sdk >= 33) pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions?.toSet().orEmpty()
    }

    override fun configurationError(permission: Permission): PermissionError? {
        val needed = when (val s = androidSpec(permission, sdk)) {
            is AndroidSpec.Runtime -> s.request - s.limited.toSet()
            is AndroidSpec.Special -> listOf(s.kind.manifestName)
            else -> emptyList()
        }
        val missing = needed.filter { it !in declared }
        return if (missing.isEmpty()) null else PermissionError(
            PermissionErrorKind.MissingManifestEntry,
            "Declare in AndroidManifest.xml: " + missing.joinToString { "<uses-permission android:name=\"$it\"/>" },
        )
    }

    override suspend fun status(permission: Permission): PermissionResult = when (val spec = androidSpec(permission, sdk)) {
        AndroidSpec.Unsupported -> PermissionResult.Unsupported
        AndroidSpec.AlwaysGranted -> PermissionResult.Granted
        AndroidSpec.LegacyNotifications ->
            if (NotificationManagerCompat.from(app).areNotificationsEnabled()) PermissionResult.Granted else PermissionResult.PermanentlyDenied
        is AndroidSpec.Special ->
            if (specialGranted(spec.kind)) PermissionResult.Granted else if (wasAsked(permission)) PermissionResult.Denied else PermissionResult.NotDetermined
        is AndroidSpec.Runtime -> runtimeStatus(permission, spec)
    }

    private fun granted(m: String) = ContextCompat.checkSelfPermission(app, m) == PackageManager.PERMISSION_GRANTED

    /**
     * Android never says "not determined" or "permanently denied". We derive them:
     * not granted + never requested by us => NotDetermined;
     * not granted + rationale should be shown => Denied (can ask again);
     * not granted + no rationale after we asked => PermanentlyDenied (needs Settings).
     */
    private fun runtimeStatus(p: Permission, spec: AndroidSpec.Runtime): PermissionResult {
        val full = if (spec.anyFull) spec.full.any(::granted) else spec.full.all(::granted)
        if (full) return PermissionResult.Granted.also { lastKnown[p] = it }
        if (spec.limited.any(::granted)) return PermissionResult.Limited
        if (!wasAsked(p)) return PermissionResult.NotDetermined
        val activity = activities.activity
        val result = if (activity != null && spec.request.isNotEmpty()) {
            if (spec.request.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }) PermissionResult.Denied
            else PermissionResult.PermanentlyDenied
        } else lastKnown[p]?.takeIf { !it.hasAccess } ?: PermissionResult.Denied
        lastKnown[p] = result
        return result
    }

    @SuppressLint("NewApi")
    private fun specialGranted(kind: SpecialKind): Boolean = when (kind) {
        SpecialKind.Overlay -> Settings.canDrawOverlays(app)
        SpecialKind.ExactAlarm -> sdk < 31 || (app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
        SpecialKind.AllFiles -> sdk < 30 || Environment.isExternalStorageManager()
    }

    private fun wasAsked(p: Permission) = prefs.getBoolean("asked.${p.id}", false)
    private fun markAsked(p: Permission) = prefs.edit().putBoolean("asked.${p.id}", true).apply()

    override fun partition(permissions: Set<Permission>): List<Set<Permission>> {
        val special = permissions.filter { androidSpec(it, sdk) is AndroidSpec.Special }
        val rest = permissions.filter { it !in special }.toSet()
        // All runtime permissions share ONE system dialog; each Settings-based permission needs its own screen.
        return buildList { if (rest.isNotEmpty()) add(rest); special.forEach { add(setOf(it)) } }
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        val specs = batch.associateWith { androidSpec(it, sdk) }
        val special = specs.entries.firstOrNull { it.value is AndroidSpec.Special }
        if (special != null) {
            requestSpecial((special.value as AndroidSpec.Special).kind)
            markAsked(special.key)
        } else {
            val manifest = specs.values.filterIsInstance<AndroidSpec.Runtime>().flatMap { it.request }.distinct()
            if (manifest.isNotEmpty()) {
                val activity = activities.activity ?: throw PermissionPlatformException(
                    PermissionError(PermissionErrorKind.NoActivity, "No ComponentActivity available to host the permission dialog"))
                withContext(Dispatchers.Main.immediate) {
                    launchForResult(activity, ActivityResultContracts.RequestMultiplePermissions(), manifest.toTypedArray())
                }
                batch.forEach(::markAsked)
            }
        }
        return batch.associateWith { status(it) }
    }

    @SuppressLint("NewApi")
    private suspend fun requestSpecial(kind: SpecialKind) {
        val activity = activities.activity ?: throw PermissionPlatformException(
            PermissionError(PermissionErrorKind.NoActivity, "No ComponentActivity available to open Settings"))
        val uri = Uri.parse("package:${app.packageName}")
        val intent = when (kind) {
            SpecialKind.Overlay -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri)
            SpecialKind.ExactAlarm -> Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri)
            SpecialKind.AllFiles -> Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri)
        }
        try {
            withContext(Dispatchers.Main.immediate) { launchForResult(activity, ActivityResultContracts.StartActivityForResult(), intent) }
        } catch (e: android.content.ActivityNotFoundException) {
            throw PermissionPlatformException(PermissionError(PermissionErrorKind.PlatformFailure, "Settings screen unavailable", e))
        }
    }

    /**
     * Uses the registry-without-lifecycle-owner overload, so NO onCreate registration is needed in the app.
     * If the Activity is destroyed mid-dialog (e.g. rotation) the result is lost: we resume with null and the
     * caller simply re-reads status (see docs/PLATFORMS.md "Known limitations").
     */
    private suspend fun <I, O> launchForResult(activity: ComponentActivity, contract: ActivityResultContract<I, O>, input: I): O? {
        var launcher: ActivityResultLauncher<I>? = null
        var destroyHook: ((Activity) -> Unit)? = null
        try {
            return suspendCancellableCoroutine { cont ->
                val hook: (Activity) -> Unit = { a -> if (a === activity && cont.isActive) cont.resume(null) }
                destroyHook = hook
                activities.addDestroyListener(hook)
                launcher = activity.activityResultRegistry.register("permissionkit#${keys.incrementAndGet()}", contract) { result ->
                    if (cont.isActive) cont.resume(result)
                }
                launcher!!.launch(input)
            }
        } finally {
            launcher?.unregister()
            destroyHook?.let(activities::removeDestroyListener)
        }
    }

    @SuppressLint("NewApi")
    override fun openSettings(target: SettingsTarget): Boolean {
        val pkg = Uri.parse("package:${app.packageName}")
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        val notifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
        val primary: Intent = when (target) {
            SettingsTarget.App -> appDetails
            SettingsTarget.Notifications -> notifications
            is SettingsTarget.ForPermission -> when (val spec = androidSpec(target.permission, sdk)) {
                is AndroidSpec.Special -> when (spec.kind) {
                    SpecialKind.Overlay -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)
                    SpecialKind.ExactAlarm -> Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg)
                    SpecialKind.AllFiles -> Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg)
                }
                AndroidSpec.LegacyNotifications -> notifications
                else -> if (target.permission == Permission.Notifications) notifications else appDetails
            }
            is SettingsTarget.ForService -> when (target.service) {
                DeviceService.Location -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                DeviceService.Bluetooth -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                DeviceService.Nfc -> Intent(Settings.ACTION_NFC_SETTINGS)
                DeviceService.Camera -> appDetails // no system toggle for camera availability
            }
        }
        // Dedicated screens can be missing on some OEM builds: fall back to the app page.
        return tryStart(primary) || (primary !== appDetails && tryStart(appDetails))
    }

    private fun tryStart(intent: Intent): Boolean =
        runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}
