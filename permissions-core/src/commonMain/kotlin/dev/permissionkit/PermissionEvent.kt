package dev.permissionkit

/** Trigger that caused the manager to re-read or update a permission state. */
enum class ChangeCause {
    /** State was read as part of permission or group registration. */
    Registration,
    /** State was updated after a permission request. */
    Request,
    /** State was reconciled after the app returned to foreground. */
    AppForeground,
    /** State was reconciled after a native platform callback. */
    NativeCallback,
    /** State was updated by an explicit [PermissionManager.reconcileNow] call. */
    Manual,
}

/**
 * Everything the manager emits. Exactly ONE event is emitted per permission transition
 * (the most specific type; [PermissionStatusChanged] is the catch-all) and one per group transition.
 */
sealed interface PermissionEvent {
    /** Time the event was created, in milliseconds since the Unix epoch. */
    val timestampMillis: Long
}

/** Baseline after registration; not a transition because no previous state exists. */
data class InitialSnapshot(
    /** Current states for registered permissions. */
    val states: Map<Permission, PermissionResult>,
    /** Permissions newly added by the registration operation. */
    val newlyRegistered: Set<Permission>,
    /** Current aggregate states for registered groups. */
    val groups: Map<String, GroupState>,
    override val timestampMillis: Long,
) : PermissionEvent

/** Common state-transition details for a permission that changed status. */
sealed interface PermissionTransitionEvent : PermissionEvent {
    /** Permission whose state changed. */
    val permission: Permission
    /** State before the transition. */
    val previous: PermissionResult
    /** State after the transition. */
    val current: PermissionResult
    /** Operation or lifecycle trigger that caused the transition. */
    val cause: ChangeCause
    /** Set when [cause] is [ChangeCause.Request]. */
    val requestId: String?
}

/** A permission changed to a state with full access. */
data class PermissionGranted(
    override val permission: Permission, override val previous: PermissionResult, override val current: PermissionResult,
    override val cause: ChangeCause, override val requestId: String?, override val timestampMillis: Long,
) : PermissionTransitionEvent

/** A permission changed to denied while another system prompt may still be possible. */
data class PermissionDenied(
    override val permission: Permission, override val previous: PermissionResult, override val current: PermissionResult,
    override val cause: ChangeCause, override val requestId: String?, override val timestampMillis: Long,
) : PermissionTransitionEvent

/** A permission changed to a denied state that requires the user to use Settings for access. */
data class PermissionPermanentlyDenied(
    override val permission: Permission, override val previous: PermissionResult, override val current: PermissionResult,
    override val cause: ChangeCause, override val requestId: String?, override val timestampMillis: Long,
) : PermissionTransitionEvent

/** A permission changed to limited or partial access. */
data class PermissionLimited(
    override val permission: Permission, override val previous: PermissionResult, override val current: PermissionResult,
    override val cause: ChangeCause, override val requestId: String?, override val timestampMillis: Long,
) : PermissionTransitionEvent

/** Access was lost (e.g. user turned it off in system Settings). */
data class PermissionRevoked(
    override val permission: Permission, override val previous: PermissionResult, override val current: PermissionResult,
    override val cause: ChangeCause, override val requestId: String?, override val timestampMillis: Long,
) : PermissionTransitionEvent

/** Access returned after an earlier [PermissionRevoked] in this manager's lifetime. */
data class PermissionRestored(
    override val permission: Permission, override val previous: PermissionResult, override val current: PermissionResult,
    override val cause: ChangeCause, override val requestId: String?, override val timestampMillis: Long,
) : PermissionTransitionEvent

/** A permission transition not represented by a more specific event type. */
data class PermissionStatusChanged(
    override val permission: Permission, override val previous: PermissionResult, override val current: PermissionResult,
    override val cause: ChangeCause, override val requestId: String?, override val timestampMillis: Long,
) : PermissionTransitionEvent

/** A queued request began processing; native prompts are serialized by the manager. */
data class PermissionRequestStarted(val requestId: String, val permissions: Set<Permission>, override val timestampMillis: Long) : PermissionEvent
/** The manager finished processing the request; this does not imply access was granted. Inspect [results]. */
data class PermissionRequestCompleted(val requestId: String, val results: Map<Permission, PermissionResult>, override val timestampMillis: Long) : PermissionEvent
/** All callers of the request went away. [whileInFlight]=true means the native prompt could not be dismissed; state still reconciles. */
data class PermissionRequestCancelled(val requestId: String, val permissions: Set<Permission>, val whileInFlight: Boolean, override val timestampMillis: Long) : PermissionEvent
/** A request failed before it could complete; inspect [error] for the cause. */
data class PermissionRequestFailed(val requestId: String, val permissions: Set<Permission>, val error: PermissionError, override val timestampMillis: Long) : PermissionEvent

/** The app returned to foreground and registered states were reconciled. */
data class AppReturnedToForeground(override val timestampMillis: Long) : PermissionEvent
/** The app entered background. */
data class AppEnteredBackground(override val timestampMillis: Long) : PermissionEvent

/** A monitored device service changed to enabled. */
data class DeviceServiceEnabled(val service: DeviceService, override val timestampMillis: Long) : PermissionEvent
/** A monitored device service changed to disabled. */
data class DeviceServiceDisabled(val service: DeviceService, override val timestampMillis: Long) : PermissionEvent

/** A permission could not be read or requested because of a configuration problem or platform status-read failure. */
data class PermissionConfigurationError(val permission: Permission?, val error: PermissionError, override val timestampMillis: Long) : PermissionEvent

/** Common fields for an aggregate state transition of a registered permission group. */
sealed interface PermissionGroupEvent : PermissionEvent {
    /** Stable name of the affected group. */
    val groupName: String
    /** Aggregate state before the transition. */
    val previous: GroupState
    /** Aggregate state after the transition. */
    val current: GroupState
    /** Permission states used to evaluate the new group state. */
    val memberStates: Map<Permission, PermissionResult>
}
/** A group changed so that all supported members have full access. */
data class GroupFullyGranted(override val groupName: String, override val previous: GroupState, override val current: GroupState, override val memberStates: Map<Permission, PermissionResult>, override val timestampMillis: Long) : PermissionGroupEvent
/** A group changed to a state where at least one, but not all, members have access. */
data class GroupPartiallyGranted(override val groupName: String, override val previous: GroupState, override val current: GroupState, override val memberStates: Map<Permission, PermissionResult>, override val timestampMillis: Long) : PermissionGroupEvent
/** A group changed to a state where no member has access. */
data class GroupDenied(override val groupName: String, override val previous: GroupState, override val current: GroupState, override val memberStates: Map<Permission, PermissionResult>, override val timestampMillis: Long) : PermissionGroupEvent
/** Group transition not covered above (e.g. back to Undetermined). */
data class GroupStatusChanged(override val groupName: String, override val previous: GroupState, override val current: GroupState, override val memberStates: Map<Permission, PermissionResult>, override val timestampMillis: Long) : PermissionGroupEvent
