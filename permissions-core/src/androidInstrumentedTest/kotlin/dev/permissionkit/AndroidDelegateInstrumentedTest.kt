package dev.permissionkit

import android.Manifest
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/** Runs on a device/emulator: exercises the real PackageManager / permission state (no dialogs). */
class AndroidDelegateInstrumentedTest {
    @get:Rule val grant: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val delegate get() = createPlatformComponents(PermissionManagerConfig()).delegate

    @Test fun getInstanceReturnsTheSharedManager() {
        assertSame(PermissionManager.getInstance(), PermissionManager.getInstance())
    }

    @Test fun grantedCameraIsReportedGranted() = runTest { assertEquals(PermissionResult.Granted, delegate.status(Permission.Camera)) }

    @Test fun declaredPermissionHasNoConfigError() { assertNull(delegate.configurationError(Permission.Camera)) }

    @Test fun undeclaredPermissionIsFlagged() {
        assertEquals(PermissionErrorKind.MissingManifestEntry, assertNotNull(delegate.configurationError(Permission.Contacts)).kind)
    }

    @Test fun fineLocationTreatsCoarseOnlyAccessAsLimited() {
        val spec = androidSpec(Permission.FineLocation, 31) as AndroidSpec.Runtime
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), spec.full)
        assertEquals(listOf(Manifest.permission.ACCESS_COARSE_LOCATION), spec.limited)
    }

    @Test fun speechIsUnsupportedOnAndroid() = runTest { assertEquals(PermissionResult.Unsupported, delegate.status(Permission.Speech)) }

    @Test fun bluetoothStateIsUnknownWhenConnectPermissionHasBeenRevoked() {
        assertEquals(ServiceState.Unknown, bluetoothServiceState { throw SecurityException("BLUETOOTH_CONNECT revoked") })
    }
}
