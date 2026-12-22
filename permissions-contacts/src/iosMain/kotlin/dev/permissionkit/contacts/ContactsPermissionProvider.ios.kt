package dev.permissionkit.contacts

import dev.permissionkit.Permission
import dev.permissionkit.PermissionError
import dev.permissionkit.PermissionErrorKind
import dev.permissionkit.PermissionProvider
import dev.permissionkit.PermissionResult
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Contacts.*
import platform.Foundation.NSBundle
import kotlin.coroutines.resume

actual class ContactsPermissionProvider actual constructor() : PermissionProvider {
    private val store = CNContactStore()

    override val supportedPermissions: Set<Permission> = setOf(Permission.Contacts)

    override fun configurationError(permission: Permission): PermissionError? =
        if (NSBundle.mainBundle.objectForInfoDictionaryKey("NSContactsUsageDescription") == null) {
            PermissionError(PermissionErrorKind.MissingInfoPlistKey, "Add NSContactsUsageDescription to the host app's Info.plist")
        } else null

    override suspend fun status(permission: Permission): PermissionResult = when (
        CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)
    ) {
        CNAuthorizationStatusAuthorized -> PermissionResult.Granted
        4L -> PermissionResult.Limited
        CNAuthorizationStatusDenied -> PermissionResult.PermanentlyDenied
        CNAuthorizationStatusRestricted -> PermissionResult.Restricted
        else -> PermissionResult.NotDetermined
    }

    override suspend fun request(batch: Set<Permission>): Map<Permission, PermissionResult> {
        if (Permission.Contacts in batch) {
            suspendCancellableCoroutine<Unit> { continuation ->
                store.requestAccessForEntityType(CNEntityType.CNEntityTypeContacts) { _, _ ->
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
        }
        return batch.associateWith { status(it) }
    }
}