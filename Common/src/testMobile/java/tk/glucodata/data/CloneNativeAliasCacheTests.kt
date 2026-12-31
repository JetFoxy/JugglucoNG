package tk.glucodata.data

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import tk.glucodata.Applic
import tk.glucodata.CloneSensorRegistry
import tk.glucodata.CloneTransport
import tk.glucodata.GlucoseReadingSource
import tk.glucodata.HistorySyncAccess
import tk.glucodata.Natives
import tk.glucodata.SensorIdentity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = CloneNativeAliasCacheTests.TestApplication::class,
    shadows = [CloneNativeAliasCacheTests.NativeInputs::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CloneNativeAliasCacheTests {
    class TestApplication : Applic() { override fun onCreate() {} }

    @Implements(value = Natives::class, callThroughByDefault = false)
    class NativeInputs {
        companion object {
            var rosterPublished = false
            @JvmStatic @Implementation fun resolveFullSensorName(sensorId: String): String? =
                FULL.takeIf { rosterPublished && (sensorId == HALF || sensorId == FULL) }
        }
    }

    @Test fun rosterPublicationRefreshesPreRosterAliasCacheAndPreservesBothReadings() {
        val oldApp = Applic.app
        Applic.app = RuntimeEnvironment.getApplication() as TestApplication
        try {
            SensorIdentity.invalidateCaches()
            NativeInputs.rosterPublished = false
            // Real WCS sequence: first unlisted stream queues a mark before its roster.
            assertTrue(CloneSensorRegistry.markCloneSensor(FULL, CloneTransport.LOCAL_ICE.code, "wear-source:WCS-123456789ab"))
            NativeInputs.rosterPublished = true
            assertEquals(FULL, Natives.resolveFullSensorName(HALF))
            assertEquals(FULL, Natives.resolveFullSensorName(FULL))
            assertEquals(FULL, SensorIdentity.resolveRoomStorageSensorId(FULL))
            assertEquals(HALF, SensorIdentity.resolveRoomStorageSensorId(HALF))
            assertFalse(SensorIdentity.matches(FULL, HALF))
            val recent = System.currentTimeMillis() / 60_000L * 60_000L
            val old = HistoryReading(timestamp = recent - 60_000L, sensorSerial = HALF,
                value = 100f, rawValue = 100f, rate = null, source = GlucoseReadingSource.CLONE_LOCAL_ICE)
            val next = HistoryReading(timestamp = recent, sensorSerial = FULL,
                value = 110f, rawValue = 110f, rate = null, source = GlucoseReadingSource.CLONE_LOCAL_ICE)
            assertEquals(listOf(old.timestamp), HistoryDisplayMerge.mergeReadings(listOf(old, next), HALF).map { it.timestamp })
            HistorySyncAccess.onNativeRosterPublished()
            assertTrue(SensorIdentity.matches(FULL, HALF))
            assertEquals(listOf(old.timestamp, next.timestamp), HistoryDisplayMerge.mergeReadings(listOf(old, next), HALF).map { it.timestamp })
        } finally {
            CloneSensorRegistry.markLocalSensor(FULL)
            SensorIdentity.invalidateCaches()
            Applic.app = oldApp
        }
    }

    private companion object {
        const val HALF = "ALIASPROBE1"
        const val FULL = "SIBI:$HALF"
    }
}
