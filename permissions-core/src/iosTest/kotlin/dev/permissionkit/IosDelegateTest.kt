package dev.permissionkit

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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

    @Test fun missingPlistKeyIsDetectedBeforeRequesting() {
        val c = createPlatformComponents(PermissionManagerConfig())
        try {
            // The test host has no usage-description keys. If your test host defines them, adjust this test.
            assertNotNull(c.delegate.configurationError(Permission.Camera))
        } finally { c.close() }
    }

    @Test fun missingPreciseLocationPurposeEntryIsDetected() {
        val c = createPlatformComponents(
            PermissionManagerConfig(ios = IosOptions(preciseLocationPurposeKey = "permissionkit.test.missing")),
        )
        try {
            val error = assertNotNull(c.delegate.configurationError(Permission.FineLocation))
            assertEquals(PermissionErrorKind.MissingInfoPlistKey, error.kind)
            assertTrue("NSLocationTemporaryUsageDescriptionDictionary" in error.message)
        } finally { c.close() }
    }

    @Test fun bluetoothAuthorizationWaitHasAnOverallTimeout() = runTest {
        val completed = awaitBluetoothAuthorizationDecision(
            timeoutMillis = 1_000,
            isDecided = { false },
            updates = MutableSharedFlow(),
        )

        assertFalse(completed)
    }
}
