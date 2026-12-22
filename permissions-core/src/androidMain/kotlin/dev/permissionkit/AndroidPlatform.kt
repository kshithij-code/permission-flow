package dev.permissionkit

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Android bootstrap. Normally automatic (see [PermissionKitInitProvider]); call [install] yourself only if you
 * disabled the provider via manifest merge rules.
 */
object PermissionKit {
    private val requestKeys = AtomicInteger()

    /** Installs Android activity tracking when the automatic manifest provider has been disabled. */
    fun install(application: Application) = AndroidPlatform.install(application)

    /** The host application initialized by [install] or the automatic startup provider. */
    fun application(): Application = AndroidPlatform.requireApp()

    /** The current host activity, or null when the app has no visible activity. */
    val currentActivity: ComponentActivity? get() = AndroidPlatform.activities.activity

    /** Registers an activity-destruction callback for provider-owned activity result requests. */
    fun addActivityDestroyListener(listener: (Activity) -> Unit) = AndroidPlatform.activities.addDestroyListener(listener)

    /** Removes a callback previously registered with [addActivityDestroyListener]. */
    fun removeActivityDestroyListener(listener: (Activity) -> Unit) = AndroidPlatform.activities.removeDestroyListener(listener)

    /** Launches one standard Android runtime-permission dialog using the current activity. */
    suspend fun requestRuntimePermissions(permissions: List<String>) {
        if (permissions.isEmpty()) return
        val activity = currentActivity ?: throw PermissionPlatformException(
            PermissionError(PermissionErrorKind.NoActivity, "No ComponentActivity available to host the permission dialog"),
        )
        withContext(Dispatchers.Main.immediate) {
            var launcher: ActivityResultLauncher<Array<String>>? = null
            var destroyHook: ((Activity) -> Unit)? = null
            try {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val hook: (Activity) -> Unit = { destroyed ->
                        if (destroyed === activity && continuation.isActive) continuation.resume(Unit)
                    }
                    destroyHook = hook
                    addActivityDestroyListener(hook)
                    launcher = activity.activityResultRegistry.register(
                        "permissionkit#${requestKeys.incrementAndGet()}",
                        ActivityResultContracts.RequestMultiplePermissions(),
                    ) { if (continuation.isActive) continuation.resume(Unit) }
                    launcher?.launch(permissions.toTypedArray())
                }
            } finally {
                launcher?.unregister()
                destroyHook?.let(::removeActivityDestroyListener)
            }
        }
    }

    /** Opens an Android Settings activity and resumes after its result or the hosting activity is destroyed. */
    suspend fun launchSettingsForResult(intent: Intent) {
        val activity = currentActivity ?: throw PermissionPlatformException(
            PermissionError(PermissionErrorKind.NoActivity, "No ComponentActivity available to open Settings"),
        )
        withContext(Dispatchers.Main.immediate) {
            var launcher: ActivityResultLauncher<Intent>? = null
            var destroyHook: ((Activity) -> Unit)? = null
            try {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val hook: (Activity) -> Unit = { destroyed ->
                        if (destroyed === activity && continuation.isActive) continuation.resume(Unit)
                    }
                    destroyHook = hook
                    addActivityDestroyListener(hook)
                    launcher = activity.activityResultRegistry.register(
                        "permissionkit#${requestKeys.incrementAndGet()}",
                        ActivityResultContracts.StartActivityForResult(),
                    ) { if (continuation.isActive) continuation.resume(Unit) }
                    launcher?.launch(intent)
                }
            } finally {
                launcher?.unregister()
                destroyHook?.let(::removeActivityDestroyListener)
            }
        }
    }
}

internal object AndroidPlatform {
    @Volatile private var app: Application? = null
    val activities = ActivityTracker() // holds only WeakReferences

    @Synchronized
    fun install(application: Application) {
        if (app != null) return
        app = application
        application.registerActivityLifecycleCallbacks(activities)
    }

    fun requireApp(): Application = app ?: error(
        "PermissionKit is not initialised. It auto-initialises via PermissionKitInitProvider; " +
            "if you removed that provider call PermissionKit.install(application) in Application.onCreate()."
    )
}

/** Zero-config initialisation: runs before Application.onCreate. */
class PermissionKitInitProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        (context?.applicationContext as? Application)?.let { PermissionKit.install(it) }
        return true
    }
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int = 0
}

/** Tracks the current ComponentActivity (needed for the Activity Result registry and rationale checks). */
internal class ActivityTracker : Application.ActivityLifecycleCallbacks {
    private var resumed: WeakReference<Activity>? = null
    private var latest: WeakReference<Activity>? = null
    private val destroyListeners = CopyOnWriteArraySet<(Activity) -> Unit>()

    /** Resumed activity if any, else the most recently created/started one. */
    val activity: ComponentActivity? get() = (resumed?.get() ?: latest?.get()) as? ComponentActivity

    fun addDestroyListener(l: (Activity) -> Unit) { destroyListeners += l }
    fun removeDestroyListener(l: (Activity) -> Unit) { destroyListeners -= l }

    override fun onActivityCreated(a: Activity, s: Bundle?) { latest = WeakReference(a) }
    override fun onActivityStarted(a: Activity) { latest = WeakReference(a) }
    override fun onActivityResumed(a: Activity) { resumed = WeakReference(a); latest = WeakReference(a) }
    override fun onActivityPaused(a: Activity) { if (resumed?.get() === a) resumed = null }
    override fun onActivityStopped(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
    override fun onActivityDestroyed(a: Activity) {
        if (latest?.get() === a) latest = null
        destroyListeners.forEach { it(a) }
    }
}
