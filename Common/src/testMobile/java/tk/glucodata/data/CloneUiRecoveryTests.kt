package tk.glucodata.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSystemClock
import tk.glucodata.Applic
import tk.glucodata.CloneSensorRegistry
import tk.glucodata.CloneTransport
import tk.glucodata.GlucoseReadingSource
import tk.glucodata.Natives

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = CloneUiRecoveryTests.TestApplication::class,
    shadows = [CloneUiRecoveryTests.NativeInputs::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CloneUiRecoveryTests {
    class TestApplication : Applic() { override fun onCreate() {} }

    @Implements(value = Natives::class, callThroughByDefault = false)
    class NativeInputs {
        companion object {
            var primary = CLONE
            var timestamp = 0L
            var globalReads = 0
            @JvmStatic @Implementation fun lastsensorname(): String = primary
            @JvmStatic @Implementation fun activeSensors() = arrayOf(CLONE, LOCAL)
            @JvmStatic @Implementation fun getGlucoseHistory(fromSec: Long): LongArray {
                globalReads++
                return longArrayOf(timestamp, 1500L, 1400L)
            }
            @JvmStatic @Implementation fun getGlucoseHistoryForSensor(serial: String, fromSec: Long): LongArray? =
                if (serial == CLONE && timestamp > fromSec) longArrayOf(timestamp, 1000L, 900L) else null
        }
    }

    @Test fun cloneUiRecoveryUsesSelectedLaneAndTransportWithoutChangingLocalRecovery() = runBlocking(Dispatchers.IO) {
        val oldApp = Applic.app
        val app = RuntimeEnvironment.getApplication() as TestApplication
        Applic.app = app
        val dao = HistoryDatabase.getInstance(app).historyDao()
        try {
            dao.deleteAllReadings()
            NativeInputs.timestamp = System.currentTimeMillis() / 1000L - 30L
            NativeInputs.primary = CLONE
            NativeInputs.globalReads = 0
            assertTrue(CloneSensorRegistry.markCloneSensor(CLONE, CloneTransport.LOCAL_ICE.code, "clone-recovery-test"))
            val cloneRepository = GlucoseRepository()
            cloneRepository.refreshSensorSerial(CLONE)
            // The global native selection can change between the dashboard's
            // sensor snapshot and this recovery request. Never read that lane.
            NativeInputs.primary = LOCAL
            ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(6))
            cloneRepository.syncLatestNativeReadingOnce()
            assertEquals(0, NativeInputs.globalReads)
            val cloned = withTimeout(10_000L) {
                var stored = dao.getSensorReadingsAtTimestamps(CLONE, listOf(NativeInputs.timestamp * 1000L))
                while (stored.isEmpty()) {
                    delay(20)
                    stored = dao.getSensorReadingsAtTimestamps(CLONE, listOf(NativeInputs.timestamp * 1000L))
                }
                stored.single()
            }
            assertEquals(GlucoseReadingSource.CLONE_LOCAL_ICE, cloned.source)
            assertEquals(100f, cloned.value, 0f)
            assertEquals(90f, cloned.rawValue, 0f)
            assertTrue(dao.getReadingsSinceForSensor(LOCAL, 0L).isEmpty())

            val localRepository = GlucoseRepository()
            localRepository.refreshSensorSerial(LOCAL)
            localRepository.syncLatestNativeReadingOnce()
            assertEquals(1, NativeInputs.globalReads)
            val local = dao.getSensorReadingsAtTimestamps(LOCAL, listOf(NativeInputs.timestamp * 1000L)).single()
            assertEquals(GlucoseReadingSource.SENSOR, local.source)
            assertEquals(150f, local.value, 0f)
        } finally {
            CloneSensorRegistry.markLocalSensor(CLONE)
            Applic.app = oldApp
        }
    }

    private companion object {
        const val CLONE = "CLONERECV01"
        const val LOCAL = "LOCALTEST02"
    }
}
