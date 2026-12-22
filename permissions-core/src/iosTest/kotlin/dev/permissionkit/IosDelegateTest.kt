package dev.permissionkit

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Runs on the iOS simulator: statuses must be readable without prompting or crashing, for every permission. */
class IosDelegateTest {
    @Test fun everyPermissionStatusIsReadable() = runTest {
        val c = createPlatformComponents(PermissionManagerConfig())
        try { Permission.all.forEach { c.delegate.status(it) } } finally { c.close() }
    }

    @Test fun androidOnlyPermissionsAreUnsupported() = runTest {
        val c = createPlatformComponents(PermissionManagerConfig())
        try { assertEquals(PermissionResult.Unsupported, c.delegate.status(Permission.SystemAlertWindow)) } finally { c.close() }
    }


    @Test fun familyPermissionsAreUnsupportedWithoutTheirProviders() = runTest {
        val c = createPlatformComponents(PermissionManagerConfig())
        try {
            assertEquals(PermissionResult.Unsupported, c.delegate.status(Permission.Camera))
            assertEquals(PermissionResult.Unsupported, c.delegate.status(Permission.FineLocation))
            assertEquals(PermissionResult.Unsupported, c.delegate.status(Permission.Notifications))
            assertEquals(PermissionResult.Unsupported, c.delegate.status(Permission.Photos))
            assertEquals(PermissionResult.Unsupported, c.delegate.status(Permission.Contacts))
            assertEquals(PermissionResult.Unsupported, c.delegate.status(Permission.Calendar))
            assertEquals(PermissionResult.Unsupported, c.delegate.status(Permission.Speech))
        } finally { c.close() }
    }
}
