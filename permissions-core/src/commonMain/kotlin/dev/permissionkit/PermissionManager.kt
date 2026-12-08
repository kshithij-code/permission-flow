package dev.permissionkit

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** iOS-specific choices applied when a manager created with [PermissionManager.create] makes requests.
 *
 * @property notificationOptions Notification authorization options requested on iOS.
 * @property preciseLocationPurposeKey Optional purpose key for requesting temporary full location accuracy.
 */
data class IosOptions(
    /** Notification authorization options requested on iOS. */
    val notificationOptions: Set<IosNotificationOption> = setOf(IosNotificationOption.Alert, IosNotificationOption.Badge, IosNotificationOption.Sound),
    /** If set (and Info.plist has NSLocationTemporaryUsageDescriptionDictionary), FineLocation requests ask for temporary full accuracy. */
    val preciseLocationPurposeKey: String? = null,
)

/** Notification authorization options that can be requested on iOS. */
enum class IosNotificationOption {
    /** Allow notification banners and alerts. */
    Alert,
    /** Allow the app icon badge to be updated. */
    Badge,
    /** Allow notification sounds. */
    Sound,
}

/** Configuration for a [PermissionManager] created with [PermissionManager.create].
 *
 * Platform defaults are used unless a dependency entry overrides the rules for that permission.
 */
data class PermissionManagerConfig(
    /** Extra/overriding dependencies, merged over the platform defaults per key. */
    val dependencies: Map<Permission, List<Dependency>> = emptyMap(),
    /** Re-read registered permission and monitored service states when the app returns to foreground. */
    val reconcileOnForeground: Boolean = true,
    /** SharedFlow extra buffer capacity per [PermissionManager.events]. See docs/ARCHITECTURE.md "Delivery guarantees". */
    val eventBufferCapacity: Int = 64,
    /** Options used by the iOS platform implementation. */
    val ios: IosOptions = IosOptions(),
)

/**
 * Event-driven manager for permission state, requests, groups, and device services.
 *
 * The manager never presents app-owned UI. Use [events] for transitions and [states] as the latest source of truth.
 * Register permissions to monitor them, or call [request] directly (requests register their permissions automatically).
 *
 * Create an independent manager with [create], or reuse the process-wide default instance with [getInstance]. Close only
 * a manager whose owner has finished; do not close the shared instance while it is in use.
 */
interface PermissionManager {
    /**
     * Hot, non-replaying stream of permission, group, request, lifecycle, service, and configuration events.
     * The bounded buffer drops oldest events under pressure; read the state flows for the latest values.
     */
    val events: SharedFlow<PermissionEvent>
    /** Current state of registered permissions; unlike [events], this retains the latest value for every permission. */
    val states: StateFlow<Map<Permission, PermissionResult>>
    /** Current aggregate state for registered permission groups. */
    val groupStates: StateFlow<Map<String, GroupState>>
    /** Current state of device services started with [monitorServices]. */
    val serviceStates: StateFlow<Map<DeviceService, ServiceState>>

    /** Reads and tracks [permissions] without prompting; the returned job completes after registration work finishes. */
    fun register(permissions: Set<Permission>): Job

    /** Registers the group's members and aggregate state without requesting any permission. */
    fun register(group: PermissionGroup): Job

    /** Stops tracking [permissions] unless a registered group still references them. */
    fun unregister(permissions: Set<Permission>): Job

    /** Stops tracking aggregate state for [name]; explicitly unregister its members if they are no longer needed. */
    fun unregisterGroup(name: String): Job

    /** Reads initial states and starts observing changes for [services]. Does not request permission access. */
    fun monitorServices(services: Set<DeviceService>): Job

    /** Stops observing [services] previously started with [monitorServices]. */
    fun stopMonitoringServices(services: Set<DeviceService>): Job

    /** Returns an immediate snapshot of the currently registered permission states. */
    fun snapshot(): Map<Permission, PermissionResult>

    /** Emits the known current state and distinct future changes for a registered [permission]. */
    fun observe(permission: Permission): Flow<PermissionResult>

    /** Emits the known current aggregate state and distinct future changes for a registered group. */
    fun observeGroup(name: String): Flow<GroupState>

    /** Requests one permission, registering it automatically if necessary. */
    suspend fun request(permission: Permission): PermissionRequestResult

    /**
     * Requests [permissions] as a batch, registering them automatically if needed.
     * When [onlyMissing] is true, permissions that already have access are skipped.
     */
    suspend fun request(permissions: Set<Permission>, onlyMissing: Boolean = true): PermissionBatchResult

    /**
     * Requests the group's required members and, when [includeOptional] is true, its optional members.
     * This does not register aggregate group state; call [register] to observe the group.
     */
    suspend fun request(group: PermissionGroup, includeOptional: Boolean = true, onlyMissing: Boolean = true): PermissionBatchResult

    /** Forces a fresh read of registered permissions and monitored services; normal consumers rarely need this. */
    suspend fun reconcileNow()
    /**
     * Sends the user to the best system screen for [target]. Returns false if nothing could be opened.
     * No OS can deep-link to a single permission toggle: the result is the app's settings page, or a dedicated
     * screen where the OS has one (see [SettingsTarget]). When the user comes back, the normal foreground
     * reconciliation emits the resulting event; there is nothing to poll or call afterwards.
     */
    fun openSettings(target: SettingsTarget = SettingsTarget.App): Boolean

    /** Stops this manager and releases its platform resources. Do not close the shared instance while the app uses it. */
    fun close()

    companion object {
        private val sharedInstance: PermissionManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { create() }

        /**
         * Returns the process-wide manager, lazily initialized with the default configuration on first access.
         * Reuse it across owners and do not call [close] while the app still depends on it.
         */
        fun getInstance(): PermissionManager = sharedInstance

        /** Creates a new, independently owned manager using [config]. The owner must call [PermissionManager.close] when finished. */
        @OptIn(ExperimentalCoroutinesApi::class)
        fun create(config: PermissionManagerConfig = PermissionManagerConfig()): PermissionManager =
            createPermissionManager(
                components = createPlatformComponents(config),
                config = config,
                dispatcher = Dispatchers.Default.limitedParallelism(1),
                clock = ::currentTimeMillis,
            )
    }
}

internal expect fun currentTimeMillis(): Long
