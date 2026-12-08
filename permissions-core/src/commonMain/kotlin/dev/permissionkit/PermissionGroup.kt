package dev.permissionkit

/**
 * Named collection of required and optional permissions whose aggregate state can be observed.
 * Registering a group reads its members but never requests them.
 */
data class PermissionGroup(
    /** Stable key used to observe, unregister, and identify group events. */
    val name: String,
    /** Permissions needed for the group's core capability. */
    val required: Set<Permission>,
    /** Additional permissions that enable optional functionality. */
    val optional: Set<Permission> = emptySet(),
) {
    /** The union of [required] and [optional] permissions. */
    val all: Set<Permission> get() = required + optional
}

/** Aggregate status for a registered [PermissionGroup]. */
enum class GroupStatus {
    /** Nothing in the group has been decided yet (or the group has no supported members). */
    Undetermined,
    /** No member has access. */
    Denied,
    /** Some members have access, or some only Limited access. See [GroupState.requiredSatisfied]. */
    PartiallyGranted,
    /** Every supported member is fully Granted. */
    FullyGranted,
}

/** Aggregate group status plus the satisfaction details for required members. */
data class GroupState(
    val status: GroupStatus,
    /** All supported required permissions have access (Granted or Limited). */
    val requiredSatisfied: Boolean,
    /** Required supported permissions that do not currently have access. */
    val missingRequired: Set<Permission>,
)

internal fun evaluateGroup(group: PermissionGroup, states: Map<Permission, PermissionResult>): GroupState {
    // Unsupported members are ignored so an iOS-only/Android-only optional permission cannot block FullyGranted.
    val relevant = group.all.filter { (states[it] ?: PermissionResult.Unsupported) != PermissionResult.Unsupported }
    val values = relevant.map { states.getValue(it) }
    val missing = group.required.filter { p ->
        val s = states[p] ?: PermissionResult.Unsupported
        s != PermissionResult.Unsupported && !s.hasAccess
    }.toSet()
    val status = when {
        values.isEmpty() -> GroupStatus.Undetermined
        values.all { it == PermissionResult.Granted } -> GroupStatus.FullyGranted
        values.any { it.hasAccess } -> GroupStatus.PartiallyGranted
        values.all { it == PermissionResult.NotDetermined } -> GroupStatus.Undetermined
        else -> GroupStatus.Denied
    }
    return GroupState(status, missing.isEmpty(), missing)
}
