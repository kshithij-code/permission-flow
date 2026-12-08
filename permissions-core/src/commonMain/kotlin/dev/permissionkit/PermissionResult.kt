package dev.permissionkit

/**
 * Normalized current permission state.
 *
 * Android does not expose native `NotDetermined` or `PermanentlyDenied` states, so the library derives them. On iOS, a denial
 * maps to [PermanentlyDenied] because the system does not show another prompt after denial. See the platform guide for details.
 */
enum class PermissionResult {
    /** No permission decision has been made or recorded. */
    NotDetermined,
    /** Full access is available. */
    Granted,
    /** Some access is available, such as selected photos or reduced location accuracy. */
    Limited,
    /** Access is denied and the platform may still allow another prompt. */
    Denied,
    /** Access is denied and the platform will not show another prompt; direct the user to Settings if appropriate. */
    PermanentlyDenied,
    /** Access is blocked by an OS restriction or policy. */
    Restricted,
    /** This permission is not supported on the current platform. */
    Unsupported;

    /** Granted or Limited: the app can use the capability (possibly partially). */
    val hasAccess: Boolean get() = this == Granted || this == Limited
    /** A native prompt may still appear. */
    val canRequestAgain: Boolean get() = this == NotDetermined || this == Denied
}

/** Processing outcome for one permission request; inspect [PermissionRequestResult.state] for the resulting access state. */
enum class RequestOutcome {
    /** The native request completed; this does not imply the permission was granted. */
    Completed,
    /** No request was needed because the permission already met the skip condition. */
    AlreadyGranted,
    /** The permission is unavailable on this platform. */
    Unsupported,
    /** A prerequisite permission did not become available. */
    DependencyNotSatisfied,
    /** A platform or configuration error prevented the request. */
    Failed,
    /** The request was cancelled or the manager was closed. */
    Cancelled,
}

/** Category describing why a permission request or configuration operation failed. */
enum class PermissionErrorKind {
    /** A required Android `<uses-permission>` entry is missing from the app manifest. */
    MissingManifestEntry,
    /** A required iOS usage-description key is missing from `Info.plist`. */
    MissingInfoPlistKey,
    /** No `ComponentActivity` was available to show or launch a platform request. */
    NoActivity,
    /** A platform operation failed unexpectedly. */
    PlatformFailure,
    /** One or more prerequisite permissions were not granted. */
    DependencyNotSatisfied,
    /** The manager was closed before the request could finish. */
    ManagerClosed,
    /** The requested permission is unsupported on this platform. */
    Unsupported,
}

/**
 * Details for a request or permission configuration failure.
 *
 * @property kind Machine-readable failure category.
 * @property message Human-readable explanation suitable for logs or app-owned error UI.
 * @property cause Underlying exception, when the platform supplied one.
 */
data class PermissionError(val kind: PermissionErrorKind, val message: String, val cause: Throwable? = null)

/**
 * Result of requesting one permission. A completed outcome may still have a denied or limited [state].
 *
 * @property requestId Identifier shared by the results and events belonging to this request.
 * @property permission Permission requested by the caller.
 * @property state Latest state observed after request processing.
 * @property outcome Processing outcome; it does not by itself indicate access.
 * @property error Optional failure details.
 */
data class PermissionRequestResult(
    val requestId: String,
    val permission: Permission,
    val state: PermissionResult,
    val outcome: RequestOutcome,
    val error: PermissionError? = null,
) {
    /** Whether the resulting state provides any access (`Granted` or `Limited`). */
    val isGranted: Boolean get() = state.hasAccess
}

/**
 * Results for a batch request, keyed by each permission that the caller requested.
 *
 * @property requestId Identifier for this batch call.
 * @property results Result for each requested permission.
 */
data class PermissionBatchResult(val requestId: String, val results: Map<Permission, PermissionRequestResult>) {
    /** Permissions whose resulting state provides access, including limited access. */
    val granted: Set<Permission> get() = results.filterValues { it.state.hasAccess }.keys
    /** Requested permissions that do not currently provide access. */
    val notGranted: Set<Permission> get() = results.keys - granted
    /** True when the non-empty batch is fully granted or limited. */
    val allGranted: Boolean get() = results.isNotEmpty() && notGranted.isEmpty()
    /** True when at least one requested permission has access and at least one does not. */
    val partiallyGranted: Boolean get() = granted.isNotEmpty() && notGranted.isNotEmpty()
}
