package tk.glucodata

import android.app.Application
import android.content.pm.PackageManager.PERMISSION_GRANTED
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, shadows = [ColdActivationNatives::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class NearbyStartupPermissionTests {
    class Activity : MainActivity() {
        val bluetooth = mutableListOf<Boolean>()
        override fun useBluetooth(value: Boolean) { bluetooth += value }
    }

    @Test fun interruptedDialogRetriesOnceWithoutReportingDenialOrDisablingBluetooth() {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val perms = BluetoothScanPermissions.foreground()
        val app = shadowOf(RuntimeEnvironment.getApplication())
        app.denyPermissions(*perms)
        val pending = Applic.scanPermissionPending
        val enabled = ColdActivationNatives.useBluetooth
        try {
            Applic.scanPermissionPending = false
            activity.onRequestPermissionsResult(MainActivity.LOCATION_PERMISSION_REQUEST_CODE, emptyArray(), intArrayOf())
            assertTrue(Applic.scanPermissionPending)
            assertNull(activity.nearbyPrompt.value)
            assertNull(app.nextStartedActivity)
            assertTrue(activity.bluetooth.isEmpty())

            Applic.scanPermissionPending = false // consumed by finepermission on resume
            activity.onRequestPermissionsResult(MainActivity.LOCATION_PERMISSION_REQUEST_CODE, emptyArray(), intArrayOf())
            assertFalse(Applic.scanPermissionPending)
            ColdActivationNatives.useBluetooth = true
            app.grantPermissions(*perms)
            activity.onRequestPermissionsResult(MainActivity.LOCATION_PERMISSION_REQUEST_CODE, perms, IntArray(perms.size) { PERMISSION_GRANTED })
            assertEquals(listOf(true), activity.bluetooth)
        } finally {
            Applic.scanPermissionPending = pending
            ColdActivationNatives.useBluetooth = enabled
        }
    }
}
