package tk.glucodata

import android.content.Context
import android.net.ConnectivityManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ScheduledThreadPoolExecutor
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = NativeHistoryTestApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WearWifiRequestTests {
    @Test fun waitingForWifiDoesNotCoverTheForegroundPermissionDialogWithSettings() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        val previous = MainActivity.thisone
        val timers = Applic.scheduler as ScheduledThreadPoolExecutor
        val before = timers.queue.toSet()
        try {
            MainActivity.thisone = activity
            UseWifi.usewifi() // no matching network is delivered
            // Run the pending startup timeout, if any, without slowing CI for four seconds.
            for (timer in timers.queue.toList() - before) if (timers.remove(timer)) timer.run()
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            UseWifi.stopusewifi()
            MainActivity.thisone = previous
        }
    }

    @Test fun startupAndCompanionShareOneRequestAndStopReleasesIt() {
        val app = RuntimeEnvironment.getApplication() as Applic
        val manager = shadowOf(app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
        val before = manager.networkCallbacks.toSet()
        try {
            UseWifi.usewifi()
            val active = manager.networkCallbacks.toSet()
            assertEquals(1, (active - before).size)
            UseWifi.usewifi()
            assertEquals(active, manager.networkCallbacks.toSet())
        } finally {
            UseWifi.stopusewifi()
        }
        assertEquals(before, manager.networkCallbacks.toSet())
    }
}
