package dev.permissionkit

import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals

/** Runs on a device/emulator: exercises the real PackageManager / permission state (no dialogs). */
class AndroidDelegateInstrumentedTest {
    private val delegate get() = createPlatformComponents(PermissionManagerConfig()).delegate

    @Test fun categoryFamilyIsUnsupportedWithoutItsProvider() = runTest {
        assertEquals(PermissionResult.Unsupported, delegate.status(Permission.Camera))
        assertEquals(PermissionResult.Unsupported, delegate.status(Permission.FineLocation))
        assertEquals(PermissionResult.Unsupported, delegate.status(Permission.Notifications))
        assertEquals(PermissionResult.Unsupported, delegate.status(Permission.Photos))
        assertEquals(PermissionResult.Unsupported, delegate.status(Permission.Contacts))
        assertEquals(PermissionResult.Unsupported, delegate.status(Permission.BluetoothScan))
        assertEquals(PermissionResult.Unsupported, delegate.status(Permission.Motion))
    }

    @Test fun speechIsUnsupportedOnAndroid() = runTest { assertEquals(PermissionResult.Unsupported, delegate.status(Permission.Speech)) }
}
