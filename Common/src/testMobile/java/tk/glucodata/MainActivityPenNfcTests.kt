package tk.glucodata

import android.app.Application
import android.nfc.Tag
import android.os.Bundle
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MainActivityPenNfcTests {
    // Android 14 mock tag technology IDs: NFC-A = 1, NFC-B = 2, ISO-DEP = 3.
    private fun tag(vararg techs: Int) = Tag::class.java.getMethod(
        "createMockTag", ByteArray::class.java, IntArray::class.java,
        Array<Bundle>::class.java, Long::class.javaPrimitiveType,
    ).invoke(null, byteArrayOf(1, 2, 3, 4), techs, Array(techs.size) { Bundle() }, 0L) as Tag

    @Test fun readerRoutesIsoDepInEitherOrderWithoutConsumingTheSensorGuard() {
        val previous = NovoPenAccess.get()
        val received = mutableListOf<Tag>()
        var enabled = false
        NovoPenAccess.register(object : NovoPenScan {
            override fun isEnabled() = enabled
            override fun onTag(activity: MainActivity, tag: Tag) { received.add(tag) }
        })
        try {
            for (pen in listOf(tag(1, 3), tag(3, 1), tag(2, 3))) {
                // Attach without native startup. Reader mode calls back off the UI thread.
                val activity = Robolectric.buildActivity(MainActivity::class.java).get()
                activity.curve = GlucoseCurve(activity)
                ReflectionHelpers.setField(activity, "nfcResumed", true)
                val other = tag(1)
                val read = FutureTask {
                    enabled = false
                    activity.onTagDiscovered(pen)
                    assertTrue(received.isEmpty())
                    enabled = true
                    activity.onTagDiscovered(other)
                    activity.onTagDiscovered(pen)
                }
                Thread(read).start()
                read.get(5, TimeUnit.SECONDS)
                assertEquals(listOf(pen), received)
                assertEquals(0L, activity.nexttime)
                received.clear()
            }
        } finally {
            ReflectionHelpers.setStaticField(NovoPenAccess::class.java, "scan", previous)
        }
    }
}
