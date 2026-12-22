package dev.permissionkit.calendar

import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.EventKit.*
import platform.Foundation.NSBundle
import platform.UIKit.UIDevice
import kotlin.coroutines.resume

actual class CalendarPermissionProvider actual constructor() : PermissionProvider {
    private val store = EKEventStore()

    override val supportedPermissions: Set<Permission> = setOf(Permission.Calendar)

    override fun configurationError(permission: Permission): PermissionError? {
        val key = if (iosMajorVersion() >= 17) "NSCalendarsFullAccessUsageDescription" else "NSCalendarsUsageDescription"
        return if (NSBundle.mainBundle.objectForInfoDictionaryKey(key) == null) {
            PermissionError(PermissionErrorKind.MissingInfoPlistKey, "Add $key to the host app's Info.plist")
        } else null
    }

    override suspend fun status(permission: Permission): PermissionResult = when (
        EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent)
    ) {
        EKAuthorizationStatusAuthorized -> PermissionResult.Granted
        4L -> PermissionResult.Limited
        EKAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        EKAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.Calendar in batch) {
            suspendCancellableCoroutine<Unit> { continuation ->
                if (iosMajorVersion() >= 17) {
                    store.requestFullAccessToEventsWithCompletion { _, _ -> if (continuation.isActive) continuation.resume(Unit) }
                } else {
                    store.requestAccessToEntityType(EKEntityType.EKEntityTypeEvent) { _, _ -> if (continuation.isActive) continuation.resume(Unit) }
                }
            }
        }
        return batch.associateWith { status(it) }
    }

    private fun iosMajorVersion(): Int = UIDevice.currentDevice.systemVersion.substringBefore('.').toIntOrNull() ?: 0
}