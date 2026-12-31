package tk.glucodata

import android.Manifest.permission.BLUETOOTH_SCAN
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NearbyPermissionTests {
    class RecordingActivity : MainActivity() {
        val bluetoothCalls = mutableListOf<Boolean>()
        override fun useBluetooth(value: Boolean) { bluetoothCalls.add(value) }
    }

    @Test
    @Config(shadows = [ColdActivationNatives::class])
    fun blockedPermissionReturnsFromSettingsOnlyResumeAnEnabledAndGrantedSensor() {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        val loaded = Applic.Nativesloaded
        val enabled = ColdActivationNatives.useBluetooth
        try {
            Applic.Nativesloaded = true
            for ((grant, stillEnabled) in listOf(false to true, true to false, true to true)) {
                val activity = Robolectric.buildActivity(RecordingActivity::class.java).get()
                ColdActivationNatives.useBluetooth = true
                app.grantPermissions(*BluetoothScanPermissions.foreground())
                app.denyPermissions(BLUETOOTH_SCAN)
                shadowOf(activity.packageManager).setShouldShowRequestPermissionRationale(BLUETOOTH_SCAN, false)
                activity.onRequestPermissionsResult(
                    MainActivity.LOCATION_PERMISSION_REQUEST_CODE,
                    arrayOf(BLUETOOTH_SCAN),
                    intArrayOf(PackageManager.PERMISSION_DENIED),
                )
                activity.finishNearbyPrompt(MainActivity.NearbyPrompt.BLOCKED, true)
                assertEquals(emptyList<Boolean>(), activity.bluetoothCalls)
                val launch = shadowOf(activity).nextStartedActivityForResult
                assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launch.intent.action)
                assertEquals("package:${activity.packageName}", launch.intent.dataString)
                assertEquals(0, launch.intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
                if (grant) app.grantPermissions(BLUETOOTH_SCAN)
                ColdActivationNatives.useBluetooth = stillEnabled
                activity.onActivityResult(launch.requestCode, Activity.RESULT_CANCELED, null)
                assertEquals(if (grant && stillEnabled) listOf(true) else emptyList(), activity.bluetoothCalls)
                assertNull(activity.nearbyPrompt.value)
            }
        } finally {
            Applic.Nativesloaded = loaded
            ColdActivationNatives.useBluetooth = enabled
        }
    }

    @Test
    fun firstGrantDoesNotEnableBluetoothWhileAnotherRequiredPermissionIsMissing() {
        val activity = Robolectric.buildActivity(RecordingActivity::class.java).get()
        val missing = android.Manifest.permission.BLUETOOTH_CONNECT
        val app = shadowOf(RuntimeEnvironment.getApplication())
        app.grantPermissions(*BluetoothScanPermissions.foreground())
        app.denyPermissions(missing)
        shadowOf(activity.packageManager).setShouldShowRequestPermissionRationale(missing, true)
        activity.onRequestPermissionsResult(
            MainActivity.LOCATION_PERMISSION_REQUEST_CODE, arrayOf(BLUETOOTH_SCAN, missing),
            intArrayOf(PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_DENIED),
        )
        assertEquals(MainActivity.NearbyPrompt.DENIED, activity.nearbyPrompt.value)
        assertEquals(emptyList<Boolean>(), activity.bluetoothCalls)
    }

    @Test
    fun deniedScanUsesPhonePromptAndRechecksAccessBeforeHandlingDismissal() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        val app = shadowOf(RuntimeEnvironment.getApplication())
        app.grantPermissions(*BluetoothScanPermissions.foreground())
        app.denyPermissions(BLUETOOTH_SCAN)
        for (blocked in listOf(false, true)) {
            shadowOf(activity.packageManager).setShouldShowRequestPermissionRationale(BLUETOOTH_SCAN, !blocked)
            activity.onRequestPermissionsResult(
                MainActivity.LOCATION_PERMISSION_REQUEST_CODE,
                arrayOf(BLUETOOTH_SCAN),
                intArrayOf(PackageManager.PERMISSION_DENIED),
            )
            assertEquals(
                if (blocked) MainActivity.NearbyPrompt.BLOCKED else MainActivity.NearbyPrompt.DENIED,
                activity.nearbyPrompt.value,
            )
        }
        app.grantPermissions(BLUETOOTH_SCAN)
        activity.finishNearbyPrompt(MainActivity.NearbyPrompt.BLOCKED, true)
        assertNull(activity.nearbyPrompt.value)
        assertNull(app.nextStartedActivity)
    }
}
