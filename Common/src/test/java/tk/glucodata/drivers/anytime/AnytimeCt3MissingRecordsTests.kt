package tk.glucodata.drivers.anytime

import android.app.AlarmManager
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import android.os.HandlerThread
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.TreeMap
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothDevice
import org.robolectric.shadows.ShadowBluetoothGatt
import tk.glucodata.Applic
import tk.glucodata.CalibrationAccess
import tk.glucodata.CalibrationProvider
import tk.glucodata.GlucoseAlarmHandler
import tk.glucodata.HistoryRepositoryAccess
import tk.glucodata.HistoryRepositoryBridge
import tk.glucodata.IntegratedStockBaseline
import tk.glucodata.Notify
import tk.glucodata.R
import tk.glucodata.SensorBluetooth
import tk.glucodata.SuperGattCallback

/** The one id [AnytimeMirrorTestNatives] accepts. */
private const val ID = "AABBCCDDEE01"
private const val ADDRESS = "AA:BB:CC:DD:EE:01"
private const val RECORD_MS = 180_000L

/** A CT3 value that missing records could change is neither shown, alarmed on, shared nor stored. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AnytimeMirrorTestApp::class, shadows = [AnytimeMirrorTestNatives::class, AnytimeMtuGattShadow::class])
class AnytimeCt3MissingRecordsTests {
    private lateinit var manager: AnytimeBleManager
    private val rows = TreeMap<Long, Float>()
    private var roomWorks = true
    private var previousBridge: Any? = null
    private val bridgeField = HistoryRepositoryAccess::class.java.getDeclaredField("bridge").apply { isAccessible = true }

    /** Level at 12 nA (113 mg/dL), except for a meal from 610 to 660. */
    private var session = (0..760).map { id ->
        val meal = if (id in 610..660) 14f * kotlin.math.sin((id - 610) / 50f * Math.PI.toFloat()) else 0f
        AnytimeRawRecord(0, id, 12f + meal, 12f + meal, 33f, ByteArray(0))
    }

    /** What each record reads when none is missing. */
    private val complete by lazy {
        AnytimeAlgorithm.computeCt3History(
            "complete", session, 0, AnytimeQr.parse("B120900000000128070X9")!!,
            AnytimeConstants.resolveFamily("SN9900000001"), emptyList(),
        ).mapValues { it.value.mgdl }
    }

    private val events get() = AnytimeMirrorTestNatives.events

    @Before
    fun setUp() {
        Applic.app = RuntimeEnvironment.getApplication() as Applic
        AnytimeMirrorTestNatives.removed = false
        AnytimeMirrorTestNatives.acceptWrite = true
        events.clear()
        Notify.pureglucoseformat = "%.0f"
        SuperGattCallback.glucosealarms = object : GlucoseAlarmHandler {
            override fun handlealarm() = Unit
            override fun setLossAlarm() {
                events += "lossAlarm"
            }
            override fun setagealarm(numsec: Long, showtime: Long) {
                events += "publish"
            }
        }
        previousBridge = bridgeField.get(HistoryRepositoryAccess)
        HistoryRepositoryAccess.register(
            Proxy.newProxyInstance(
                HistoryRepositoryBridge::class.java.classLoader, arrayOf(HistoryRepositoryBridge::class.java),
            ) { _, _, args ->
                if (roomWorks) (args[1] as LongArray).zip((args[2] as FloatArray).toList()).forEach { (at, mgdl) -> rows[at] = mgdl }
                roomWorks
            } as HistoryRepositoryBridge,
        )
        AnytimeRegistry.addSensor(
            Applic.app, "SN9900000001", ADDRESS, "SN9900000001", "B120900000000128070X9", connectNow = false,
        )
        start()
    }

    @After
    fun tearDown() {
        stop()
        AnytimeRegistry.removeSensor(Applic.app, ID)
        bridgeField.set(HistoryRepositoryAccess, previousBridge)
        CalibrationAccess.unregisterForTests()
        AnytimeMirrorTestNatives.lossAlarm = false
        AnytimeMirrorTestNatives.alarmLow = 70f
        Applic.unit = 0
        lastFound.setLong(null, 0L)
        SuperGattCallback.glucosealarms = null
        Applic.app = null
    }

    private fun start() {
        manager = AnytimeBleManager(ID, 0L)
        manager.restoreFromPersistence(Applic.app)
        SensorBluetooth.gattcallbacks.add(manager)
        val phase = field("phase")
        phase.set(manager, phase.type.enumConstants.first { it.toString() == "STREAMING" })
    }

    private fun stop() {
        SensorBluetooth.gattcallbacks.remove(manager)
        manager.setPause(true)
        (field("handlerThread").get(manager) as HandlerThread).quit()
    }

    private fun field(name: String) = AnytimeBleManager::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun call(name: String, vararg args: Any) =
        AnytimeBleManager::class.java.declaredMethods.single { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(manager, *args)

    private fun live(id: Int) = call("processRawRecords", listOf(session[id]), true)

    /** As if the sensor no longer had what it is asked for. */
    private fun liveWithoutDelivery(id: Int) {
        live(id)
        while (nextRequest() != null) answer()
    }

    private val tx = BluetoothGattCharacteristic(UUID.randomUUID(), BluetoothGattCharacteristic.PROPERTY_WRITE, 0)

    private fun connection(): BluetoothGatt {
        val connection = SuperGattCallback::class.java.getDeclaredField("mBluetoothGatt").apply { isAccessible = true }
        return connection.get(manager) as BluetoothGatt? ?: run {
            val device = ShadowBluetoothDevice.newInstance(ADDRESS)
            ShadowBluetoothGatt.newInstance(device).also {
                Shadow.extract<AnytimeMtuGattShadow>(it).peer = device
                connection.set(manager, it)
                field("charWrite").set(manager, tx)
            }
        }
    }

    /** Sends the next request of the running pull. @return the records it asks for, or null once it has ended. */
    private fun nextRequest(): IntRange? {
        if (!pullsStarted()) return null
        val gatt = connection()
        val written = Shadow.extract<AnytimeMtuGattShadow>(gatt).writes
        // A pull resumed on a new connection has sent its first request by itself.
        val before = written.size - if (field("historyPullInFlight").getBoolean(manager)) 1 else 0
        (field("historyBackfillRunnable").get(manager) as Runnable).run()
        if (!pullsStarted()) return null
        shadowOf((field("handlerThread").get(manager) as HandlerThread).looper).idle()
        assertEquals("one request sent", before + 1, written.size)
        manager.onCharacteristicWrite(gatt, tx, BluetoothGatt.GATT_SUCCESS)
        val first = field("historyPullInFlightStartId").getInt(manager)
        return first until first + field("historyPullInFlightCount").getInt(manager)
    }

    /** The sensor answers a request with records [ids], or says that it has none. */
    private fun answer(vararg ids: Int) {
        AnytimeBleManager::class.java.getDeclaredMethod("releaseProtocolResponseSlot", Byte::class.javaObjectType)
            .apply { isAccessible = true }.invoke(manager, null)
        call("processRawRecords", ids.map(session::get), false)
    }

    /** The sensor leaves a request unanswered. */
    private fun noAnswer() = (field("historyPullTimeoutRunnable").get(manager) as Runnable).run()

    /** The connection drops, and on the next one the sensor says that its session is still running. */
    private fun reconnected() {
        call("clearGattCallbacks")
        call("clearGattReferences")
        call("beginGattSession")
        val gatt = connection()
        call("handleResetResponse", ByteArray(14).also { it[0] = 0x11; it[2] = 1 })
        val looper = shadowOf((field("handlerThread").get(manager) as HandlerThread).looper)
        looper.idleFor(Duration.ofMillis(500))
        manager.onCharacteristicWrite(gatt, tx, BluetoothGatt.GATT_SUCCESS)
        looper.idle()
    }

    /**
     * What is asked for on one connection, with live readings [lives]. Of the missing records the
     * sensor has only [there]; for the others it says so, or doesn't answer. Without the requests for
     * records after the last reading, with which a pull on a new connection ends.
     */
    private fun requests(lives: IntRange, there: Int? = null, answersEmpty: Boolean = true): List<IntRange> {
        val asked = mutableListOf<IntRange>()
        fun untilThePullEnds() {
            while (true) {
                val ids = nextRequest() ?: return
                if (ids.first <= field("lastGlucoseId").getInt(manager)) asked += ids
                assertTrue("${asked.size} requests", asked.size < 100)
                if (there != null && there in ids) answer(there) else if (answersEmpty) answer() else noAnswer()
            }
        }
        untilThePullEnds()
        for (id in lives) {
            live(id)
            untilThePullEnds()
        }
        return asked
    }

    private fun knows(id: Int) = (field("rawAlgorithmWindow").get(manager) as Map<*, *>).containsKey(id)

    /** Records [ids] arrive in one pull that then ends. */
    private fun pulled(ids: Iterable<Int>, complete: Boolean = true) {
        field("historyBackfillActive").setBoolean(manager, true)
        field("historyBackfillReason").set(manager, "post-init")
        ids.chunked(15).forEach { chunk -> call("processRawRecords", chunk.map(session::get), false) }
        call("finishHistoryBackfill", complete, false)
    }

    /** Followed from the start up to [last], as if by live readings and pulls alike. */
    private fun followed(last: Int) {
        // Dates the session, so that nothing here falls into the warm-up.
        val start = System.currentTimeMillis() - (last + 1) * RECORD_MS
        for (name in listOf("glucoseTimelineStartAtMs", "sensorStartAtMs")) field(name).setLong(manager, start)
        pulled(0..last)
        // The pulls that follow the first live reading are over.
        for (name in listOf("freshPostLiveBackfillStarted", "freshOlderBackfillStarted")) field(name).setBoolean(manager, true)
        events.clear()
    }

    private val lastFound = SuperGattCallback::class.java.getDeclaredField("lastfoundL").apply { isAccessible = true }

    private fun scheduledAlarms() =
        shadowOf(Applic.app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).scheduledAlarms

    private fun heldLiveId() = field("ct3HeldLiveId").getInt(manager)

    private fun pullsStarted(): Boolean = field("historyBackfillActive").getBoolean(manager)

    /** The current reading, by when it was measured. */
    private fun newestRow() = rows.lastEntry()!!.toPair()

    private fun assertNothingShown(what: String) {
        assertEquals(what, emptyList<String>(), events.filter { it == "publish" || it == "write" })
        assertTrue(what, rows.keys.none { it > System.currentTimeMillis() - RECORD_MS / 2 })
    }

    @Test
    fun joiningARunningSensorShowsNothingUntilItsHistoryIsIn() {
        live(700)

        assertNothingShown("the first reading, computed cold")
        assertEquals(700, heldLiveId())
        assertEquals(0L, field("lastGlucoseAtMs").getLong(manager))
        assertTrue(manager.getDetailedBleStatus().startsWith(Applic.app.getString(R.string.anytime_status_missing_records)))

        pulled(677..700)
        assertNothingShown("the last 24 records only")
        assertEquals(700, heldLiveId())

        pulled(0..676)
        assertEquals(listOf("publish"), events.filter { it == "publish" })
        assertTrue("write" in events)
        assertEquals(complete.getValue(700), newestRow().second, 0.1f)
        assertEquals(-1, heldLiveId())
        assertFalse(manager.getDetailedBleStatus().startsWith(Applic.app.getString(R.string.anytime_status_missing_records)))
        assertTrue(AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, ID).isEmpty())
    }

    @Test
    fun aReadingAfterAGapWaitsForTheRecordsItNeeds() {
        followed(609)

        live(636) // The meal is at its height; the last known record was before it.

        assertNothingShown("limited to one step up from before the meal")
        assertEquals(636, heldLiveId())
        assertTrue("asks for what is missing", pullsStarted())

        pulled(610..635)
        assertEquals(1, events.count { it == "publish" })
        assertEquals(complete.getValue(636), newestRow().second, 0.1f)
        assertTrue("well above the start of the meal", newestRow().second > 180f)
    }

    @Test
    fun missingRecordsAreAskedForBeforeAnythingIsAssumedAboutThem() {
        followed(699)
        live(701)
        assertNothingShown("record 700 is on its way")
        assertTrue(pullsStarted())

        pulled(700..700)
        assertEquals(listOf("publish"), events.filter { it == "publish" })
        assertEquals("exact", complete.getValue(701), newestRow().second, 0f)
    }

    @Test
    fun aGapThatNoLongerMattersIsNotWaitedForAgain() {
        followed(699)
        val firstShown = (701..720).first { liveWithoutDelivery(it); heldLiveId() < 0 }
        assertTrue("$firstShown", firstShown <= 710)
        events.clear()
        live(firstShown + 1)
        assertEquals("at once", listOf("publish"), events.filter { it == "publish" })
        assertFalse(pullsStarted())
    }

    @Test
    fun aReadingIsShownAgainAsSoonAsTheGapNoLongerMatters() {
        followed(660)
        val firstShown = (671..760).first { liveWithoutDelivery(it); heldLiveId() < 0 }
        assertTrue("held at first, shown at $firstShown", firstShown in 680..720)
        assertEquals(complete.getValue(firstShown), newestRow().second, 6f)
        assertTrue("without the missing records", AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, ID).isNotEmpty())
    }

    @Test
    fun withoutTheStartOfTheSessionNoTimeoutReleasesAReading() {
        for (id in 640..760) liveWithoutDelivery(id)
        assertNothingShown("four hours of live readings")
        assertEquals(760, heldLiveId())
        assertTrue(rows.isEmpty())
        assertEquals("none is lost", 121, AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, ID).size)

        pulled(0..639)
        assertEquals("all of them once it does", 760 - 20 + 1, rows.size)
        assertEquals(complete.getValue(760), newestRow().second, 0.1f)
    }

    @Test
    fun missingRecordsAreOnlyAskedForAFewTimesWithoutAnyAnswer() {
        var pulls = 0
        for (id in 700..720) {
            live(id)
            if (!pullsStarted()) continue
            pulls++
            call("finishHistoryBackfill", false, false)
        }
        // Besides those that joining itself starts.
        assertEquals(3, pulls)
        assertEquals(720, heldLiveId())

        // A new connection may ask again.
        call("beginGattSession")
        live(721)
        assertTrue(pullsStarted())
    }

    /** Both are from the review of #1330: the records around the gap show nothing of the dip in it. */
    @Test
    fun aDipInAGapThatIsNeverFilledDoesNotTurnALowIntoANormalReading() {
        val dips = listOf(
            listOf(7.32f, 6.71f, 6.27f, 6.03f, 6.03f, 6.27f, 6.71f, 7.32f),
            listOf(8f, 8f, 8f, 6.50f, 5.40f, 5.00f, 5.40f, 6.50f),
        )
        for ((case, dip) in dips.withIndex()) {
            session = (0..760).map { id ->
                val nA = dip.getOrNull(id - 701) ?: 8f
                AnytimeRawRecord(0, id, nA, nA, 33f, ByteArray(0))
            }
            val full = AnytimeAlgorithm.computeCt3History(
                "dip-$case", session, 0, AnytimeQr.parse("B120900000000128070X9")!!,
                AnytimeConstants.resolveFamily("SN9900000001"), emptyList(),
            ).mapValues { it.value.mgdl }
            if (case == 0) assertEquals(69f, full.getValue(710), 0f) else assertEquals(67f, full.getValue(711), 0f)
            followed(700)
            var shown = 0
            for (id in 709..750) {
                liveWithoutDelivery(id)
                if (heldLiveId() >= 0) continue
                shown++
                assertEquals("case ${case + 1}, record $id", full.getValue(id) < 70f, newestRow().second < 70f)
            }
            assertTrue("case ${case + 1}: $shown readings shown", shown >= 20)
            tearDown()
            rows.clear()
            setUp()
        }
    }

    @Test
    fun aReadingNearAnAlertLimitWaitsLonger() {
        fun firstShown(limit: Float, unit: Int = 0): Int {
            AnytimeMirrorTestNatives.alarmLow = limit
            Applic.unit = unit
            followed(699)
            val id = (703..760).first { liveWithoutDelivery(it); heldLiveId() < 0 }
            tearDown()
            rows.clear()
            setUp()
            return id
        }
        val far = firstShown(70f)
        val near = firstShown(112f)
        assertTrue("$near next to the limit, otherwise $far", near > far)
        assertEquals("in mmol/L", near, firstShown(112f / 18.0182f, unit = 1))
    }

    @Test
    fun aReadingBehindASecondGapStaysHeldUntilThatOneWasAskedFor() {
        followed(609)
        pulled(630..699)
        events.clear()
        rows.clear()
        live(701)
        assertEquals(701, heldLiveId())

        // The pull ends after it has asked for the first gap only.
        assertEquals(610..624, nextRequest())
        call("finishHistoryBackfill", true, false)
        assertEquals("still waiting for 700", 701, heldLiveId())
        assertNothingShown("700 was not asked for")

        pulled((610..629) + 700)
        assertEquals(listOf("publish"), events.filter { it == "publish" })
        assertEquals(complete.getValue(701), newestRow().second, 0f)
    }

    /** At the floor a value is shown as it is, one just above it with the user's calibration. */
    @Test
    fun aCalibrationDoesNotHideThatAReadingMayBeAtTheFloor() {
        var shown = 0
        for (level in listOf(3.7704f, 3.7744f, 3.7836f)) {
            session = (0..740).map { id ->
                val nA = if (id < 500) 10f else if (id in 650..657) 4.2667f else level
                AnytimeRawRecord(0, id, nA, nA, 33f, ByteArray(0))
            }
            val full = AnytimeAlgorithm.computeCt3History(
                "floor-$level", session, 0, AnytimeQr.parse("B120900000000128070X9")!!,
                AnytimeConstants.resolveFamily("SN9900000001"), emptyList(),
            ).mapValues { (_, result) -> if (result.atFloor) result.mgdl else result.mgdl + 45f }
            CalibrationAccess.register(object : CalibrationProvider {
                override fun hasActiveCalibration(isRawMode: Boolean, sensorId: String?) = true

                override fun getCalibratedValue(
                    value: Float, timestamp: Long, isRawMode: Boolean, emitDiagnostics: Boolean, sensorId: String?,
                ) = value + 45f

                override fun getIntegratedCalibratedSeries(
                    values: FloatArray, timestamps: LongArray, isRawMode: Boolean, sensorId: String?,
                ) = FloatArray(values.size) { values[it] + 45f }
            })
            followed(649)
            for (id in 658..740) {
                liveWithoutDelivery(id)
                if (heldLiveId() >= 0) continue
                shown++
                val now = newestRow().second
                assertEquals("$level, record $id: $now, ${full[id]}", full.getValue(id) < 70f, now < 70f)
            }
            tearDown()
            rows.clear()
            setUp()
        }
        assertTrue("$shown shown", shown > 0)
    }

    @Test
    fun aHeldReadingReachesTheWatchsOwnStorage() {
        bridgeField.set(HistoryRepositoryAccess, null)
        followed(609)
        live(636)
        assertEquals(636, heldLiveId())
        // Its successor is due by the time the missing records are in.
        @Suppress("UNCHECKED_CAST")
        (field("ct3ProvisionalHistory").get(manager) as MutableMap<Int, Long>).compute(636) { _, at -> at!! - 2 * RECORD_MS }

        AnytimeMirrorTestNatives.acceptWrite = false
        pulled(610..635)
        assertTrue("not saved, so still to do", 636 in AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, ID))
        AnytimeMirrorTestNatives.acceptWrite = true
        call("finishHistoryBackfill", false, false)
        assertEquals(complete.getValue(636), AnytimeMirrorTestNatives.historyValues.last() * 10f, 0.1f)
        assertEquals(-1, heldLiveId())
        assertTrue(AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, ID).isEmpty())
    }

    @Test
    fun aReadingDoesNotSaveThePreviousCodeOverANewOne() {
        followed(699)
        val newCode = "B120900000000150070X9"
        AnytimeRegistry.addSensor(
            Applic.app, "SN9900000001", ADDRESS, "SN9900000001", newCode, connectNow = false,
        )
        // Before the setup screen gets to reconnecting it.
        live(700)
        assertEquals(newCode, AnytimeRegistry.loadQrContent(Applic.app, ID))
        assertEquals(1.5f, AnytimeRegistry.loadKValue(Applic.app, ID), 0f)
        assertEquals(1.5f, (field("qr").get(manager) as AnytimeQrCalibration).k, 0f)
    }

    /**
     * As if nothing had been missing, whichever record the held reading had used it on. If the
     * record never arrives, the possible levels it was set at differ, so most readings stay held.
     */
    @Test
    fun aFingerstickEnteredDuringAGapCountsAsInTheFullHistory() {
        for (delivered in listOf(true, false)) {
            val entered = AnytimeReferenceCalibrationRecord(700, 1400, acceptedAtMs = 1L)
            val known = if (delivered) session else session.filter { it.glucoseId != 700 }
            val full = AnytimeAlgorithm.computeCt3History(
                "fingerstick-$delivered", known.filter { it.glucoseId <= 730 }, 0, AnytimeQr.parse("B120900000000128070X9")!!,
                AnytimeConstants.resolveFamily("SN9900000001"), listOf(entered),
            ).mapValues { it.value.mgdl }
            followed(699)
            field("lastReferenceBgMgdlTimes10").setInt(manager, 1400)
            field("lastReferenceBgGlucoseId").setInt(manager, 700)
            field("referenceCalibrationRecords").set(manager, listOf(entered))

            live(701)
            assertEquals(701, heldLiveId())
            assertEquals("used on the held one", 701, AnytimeAlgorithm.ct3ReferenceUsedAt(ID, 700))
            if (delivered) pulled(700..700)
            fun compare(id: Int): Boolean {
                if (delivered) live(id) else liveWithoutDelivery(id)
                if (heldLiveId() >= 0) return false
                assertEquals("delivered: $delivered, record $id", full.getValue(id), newestRow().second, 0f)
                return true
            }
            val shown = (702..715).count(::compare)
            if (delivered) assertEquals(14, shown) else assertTrue("$shown", shown > 0)
            assertTrue("used: ${full.getValue(715)}", abs(full.getValue(715) - complete.getValue(715)) > 10f)
            val usedOn = if (delivered) 700 else 701
            assertEquals(usedOn, AnytimeAlgorithm.ct3ReferenceUsedAt(ID, 700))

            stop()
            AnytimeAlgorithm.clearNativePortState(ID)
            start()
            assertEquals("after a restart", delivered, compare(716))
            assertEquals("replayed on the same record", usedOn, AnytimeAlgorithm.ct3ReferenceUsedAt(ID, 700))
            tearDown()
            rows.clear()
            setUp()
        }
    }


    /** From the review of #1330: the pull that got no answers ended before it reached the fourth gap. */
    @Test
    fun aGapThatNoRequestReachedIsAskedForFirst() {
        val gaps = listOf(610, 630, 650, 670)
        followed(609)
        pulled((610..689) - gaps.toSet())
        events.clear()
        rows.clear()

        live(691)
        val asked = generateSequence { nextRequest()?.also { noAnswer() } }.map { it.first }.toList()
        assertEquals("the limit stays", listOf(610, 610, 630, 630, 650), asked)
        assertEquals(691, heldLiveId())
        assertNothingShown("670 and 690 were not asked for")

        live(692)
        assertEquals("the fourth gap", 670, nextRequest()!!.first)
        answer(670)
        assertEquals(690, nextRequest()!!.first)
        answer(690)
        assertEquals(null, nextRequest())
        assertEquals("now all of them were", listOf("publish"), events.filter { it == "publish" })
        assertEquals(complete.getValue(692), newestRow().second, 6f)
    }

    @Test
    fun theRestOfALongGapIsAskedForBeforeAnythingIsAssumedAboutIt() {
        followed(659)
        fun ask(id: Int): List<IntRange> {
            live(id)
            return generateSequence { nextRequest()?.also { answer() } }.toList()
        }
        assertEquals(listOf(660..674, 660..674), ask(700))
        assertEquals(listOf(675..689, 675..689), ask(701))
        assertNothingShown("690 to 699 were not asked for")
        // All of them were, so from here on the reading only waits until they no longer matter.
        assertEquals(690, ask(702).first().first)
        val firstShown = (702..760).first { id -> if (id > 702) ask(id); heldLiveId() < 0 }
        assertEquals(complete.getValue(firstShown), newestRow().second, 6f)
    }

    /** One record came in late and another went missing: as many as before, but not the same. */
    /** From the review of #1330: each connection spent its requests on the same records. */
    @Test
    fun aLaterConnectionReachesARecordBehindTheOnesTheSensorNoLongerHas() {
        followed(599)
        val first = requests(700..704, there = 690)
        assertEquals("the limit", listOf(600, 600, 615, 615, 630, 630), first.map { it.first })

        reconnected()
        val second = requests(705..709, there = 690)
        assertEquals("behind them", listOf(645, 645, 660, 660, 675, 675, 690), second.map { it.first }.take(7))
        assertTrue(knows(690))
        assertFalse(knows(689))
    }

    @Test
    fun withoutAnyAnswerALaterConnectionGoesOnToo() {
        followed(599)
        fun starts(lives: IntRange) = requests(lives, there = 623, answersEmpty = false).map { it.first }
        assertEquals("one at a time after the first timeout", listOf(600, 615, 616), starts(700..704).distinct())
        reconnected()
        val second = starts(705..709)
        assertEquals("probe the next untried block on a fresh link", 617, second.first())
        assertTrue("623 was recovered in that block", knows(623))
        assertTrue("bounded retries", second.size <= 10)
    }

    @Test
    fun afterProcessRestartRepairResumesButPriorRequestsCannotReleaseLive() {
        followed(599)
        val first = requests(700..704)
        val next = (600..699).first { id -> first.none { id in it } }
        assertTrue(next > 600)
        assertTrue("checkpoint matches this transmitter session", 600 in AnytimeRegistry.loadCt3RepairHint(Applic.app, ID, field("sensorStartAtMs").getLong(manager)))
        stop()
        start()
        assertTrue("only the scheduler recovered the checkpoint", 600 in (field("ct3Tried").get(manager) as Set<*>))
        events.clear()
        rows.clear()
        val second = requests(705..705)
        assertEquals("past settled requests, not back to 600", next, second.first().first)
        assertEquals(705, heldLiveId())
        assertNothingShown("previous process is not evidence on this connection")
    }

    /** What did not arrive once may still do so later. */
    @Test
    fun afterEveryMissingRecordWasAskedForANewRoundStarts() {
        followed(599)
        var id = 700
        fun connection(there: Int? = null): Set<Int> =
            requests(id..id + 3, there).flatten().toSet().also { id += 4; reconnected() }
        val missing = (600..699).toSet()
        val asked = mutableSetOf<Int>()
        var connections = 0
        while (!asked.containsAll(missing)) {
            asked += connection()
            assertTrue("${++connections} connections", connections < 4)
        }
        repeat(3) { if (!knows(690)) connection(there = 690) }
        assertTrue(knows(690))
    }

    /** Only where a pull starts carries over. Before a reading is used, its connection asks for all of them. */
    @Test
    fun whatAnEarlierConnectionAskedForDoesNotReleaseAReading() {
        followed(659)
        val shown = (700..740).first { id -> requests(id..id); heldLiveId() < 0 }
        reconnected()
        events.clear()
        rows.clear()
        assertEquals(setOf(660, 675), requests(shown + 1..shown + 1).map { it.first }.toSet())
        assertEquals(shown + 1, heldLiveId())
        assertNothingShown("690 to 699 were not asked for on this connection")
        requests(shown + 2..shown + 2)
        assertEquals(complete.getValue(shown + 2), newestRow().second, 6f)
    }

    @Test
    fun aRequestThatTheConnectionDroppedOnIsRepeatedFirst() {
        followed(599)
        live(641)
        assertEquals(600..614, nextRequest())
        answer(*(600..614).toList().toIntArray())
        assertEquals(615..629, nextRequest())
        reconnected()
        assertEquals(615..629, nextRequest())
    }

    @Test
    fun aNewSessionForgetsWhatWasAskedForBefore() {
        followed(599)
        requests(700..704)
        reconnected()
        requests(705..705)
        val oldStart = field("sensorStartAtMs").getLong(manager)
        assertTrue("real, settled scheduling progress", AnytimeRegistry.loadCt3RepairHint(Applic.app, ID, oldStart).isNotEmpty())
        assertTrue("same transmitter, different session", AnytimeRegistry.loadCt3RepairHint(Applic.app, ID, oldStart + RECORD_MS).isEmpty())
        live(5)
        assertTrue("a rollback removes the old session's checkpoint", AnytimeRegistry.loadCt3RepairHint(Applic.app, ID, oldStart).isEmpty())
        for (name in listOf("ct3Tried", "ct3Requested", "ct3NotDelivered")) {
            assertEquals(name, emptySet<Int>(), field(name).get(manager))
        }
    }

    @Test
    fun aNewGapIsAskedForAfterTheTriesForAnotherOneAreUsedUp() {
        followed(699)
        session = session.mapIndexed { id, record -> if (id > 699) record.copy(iwNa = 30f, ibNa = 30f) else record }
        for (id in 702..706) liveWithoutDelivery(id)
        assertEquals("still held", 706, heldLiveId())
        assertFalse(pullsStarted())
        call("processRawRecords", listOf(session[700]), false)
        live(708)
        assertEquals(707, nextRequest()!!.first)
    }

    @Test
    fun aRecordTheSensorNoLongerHasDoesNotKeepALaterOneFromBeingAskedFor() {
        for (answersEmpty in listOf(true, false)) {
            val gone = if (answersEmpty) 500 else 501
            followed(499)
            if (!answersEmpty) call("processRawRecords", listOf(session[500]), false)
            pulled(gone + 1..699)
            live(700)
            while (nextRequest() != null) answer()
            events.clear()
            rows.clear()

            // On the same connection, 701 goes missing too, but the sensor still has that one.
            live(702)
            assertNothingShown("701 was not asked for yet")
            var requests = 0
            while (true) {
                val ids = nextRequest() ?: break
                assertTrue("${++requests} requests", requests < 10)
                when {
                    701 in ids -> answer(701)
                    answersEmpty -> answer()
                    else -> noAnswer()
                }
            }
            assertEquals("701 first, as $gone was asked for before", 1, requests)
            assertEquals(listOf("publish"), events.filter { it == "publish" })
            assertEquals(complete.getValue(702), newestRow().second, 2f)
            tearDown()
            rows.clear()
            setUp()
        }
    }

    @Test
    fun aSensorThatDoesNotAnswerIsNotAskedForever() {
        followed(609)
        live(636)
        val timeout = field("historyPullTimeoutRunnable").get(manager) as Runnable
        var timeouts = 0
        while (pullsStarted() && timeouts < 50) {
            field("historyPullInFlight").setBoolean(manager, true)
            timeout.run()
            timeouts++
        }
        assertEquals(5, timeouts)
        assertNothingShown("after the timeouts")
        assertEquals(636, heldLiveId())
    }

    @Test
    fun theLossOfSignalStateStaysActiveWhileReadingsAreHeldBack() {
        followed(609)
        val status = SuperGattCallback::class.java.getDeclaredField("constatstatusstr").apply { isAccessible = true }
        live(610)
        field("streamingSinceMs").setLong(manager, System.currentTimeMillis() - 3_600_000L)
        assertTrue(manager.reconnect(System.currentTimeMillis()))
        assertFalse("shown readings", "signal" in status.get(manager).toString().lowercase())

        live(636)
        // The alarm goes by the last reading and asks for a reconnect; the link itself is fine.
        assertTrue(manager.reconnect(System.currentTimeMillis()))
        assertTrue(status.get(manager).toString(), "signal" in status.get(manager).toString().lowercase())
    }

    @Test
    fun aJoinedSensorWithoutAnyReadingStillSetsOffTheLossAlarm() {
        AnytimeMirrorTestNatives.lossAlarm = true
        for (id in 700..703) live(id)
        // Only once: each one would put the alarm off again.
        assertEquals(listOf("lossAlarm"), events)
    }

    @Test
    fun aSignalErrorDoesNotCountAsAReadingForTheLossAlarm() {
        followed(699)
        AnytimeMirrorTestNatives.lossAlarm = true
        // Three records above 70 nA: the third is a signal error.
        for (id in 700..702) call("processRawRecords", listOf(session[id].copy(iwNa = 80f, ibNa = 80f)), true)
        field("lossAlarmArmed").setBoolean(manager, false)
        call("processRawRecords", listOf(session[703].copy(iwNa = 80f, ibNa = 80f)), true)
        assertFalse(field("lossAlarmArmed").getBoolean(manager))
    }

    @Test
    fun anOutageThatIsAlreadyCountedIsNotPutOff() {
        AnytimeMirrorTestNatives.lossAlarm = true
        val lastReading = System.currentTimeMillis() - 60_000L
        lastFound.setLong(null, lastReading)
        live(700)
        assertEquals(emptyList<String>(), events)
        assertEquals(lastReading, lastFound.getLong(null))
        assertEquals(1, scheduledAlarms().size)
        val at = scheduledAlarms().single().triggerAtMs
        assertTrue("$at", abs(at - lastReading - Notify.glucosetimeout) <= 30_000L)
    }

    @Test
    fun anOverdueOutageKeepsItsStart() {
        AnytimeMirrorTestNatives.lossAlarm = true
        val lastReading = System.currentTimeMillis() - 7_200_000L
        lastFound.setLong(null, lastReading)
        live(700)
        assertEquals("no new waiting time", emptyList<String>(), events)
        assertEquals(lastReading, lastFound.getLong(null))
        val at = scheduledAlarms().single().triggerAtMs - System.currentTimeMillis()
        assertTrue("$at", at in 0..Notify.glucosetimeout + 30_000L)
    }

    @Test
    fun thePlainFormulaDoesNotStepInWhileRecordsAreMissing() {
        breakPort()
        live(700)
        assertNothingShown("280 mg/dL instead of 113")
        assertEquals(700, heldLiveId())
    }

    @Test
    fun thePlainFormulaStillStepsInWhenNothingIsMissing() {
        followed(699)
        live(700)
        breakPort()
        live(701)
        assertEquals(2, events.count { it == "publish" })
        assertEquals(-1, heldLiveId())
    }

    /** Makes the live calculation throw. */
    private fun breakPort() {
        val port = AnytimeAlgorithm::class.java.getDeclaredMethod("nativePortFor", String::class.java)
            .apply { isAccessible = true }.invoke(AnytimeAlgorithm, ID)
        val broken = object : AbstractList<Any>() {
            override val size = 1
            override fun get(index: Int): Any = error("broken")
        }
        port.javaClass.getDeclaredField("assumed").apply { isAccessible = true }.set(port, broken)
    }

    @Test
    fun heldReadingsAreStillStoredAfterARestart() {
        live(700)
        pulled(677..700)
        stop()
        start()
        pulled(0..676)
        assertEquals(701 - 20, rows.size)
        (0..700).filter { it >= 677 }.forEach { id ->
            assertEquals("record $id", complete.getValue(id), rows.values.toList()[id - 20], 0.1f)
        }
    }

    @Test
    fun recordsPulledBehindTheFirstLiveReadingAreStored() {
        followed(650)
        val before = rows.size
        // A reconnect: the pull is open-ended, and the live reading overtakes it.
        field("historyBackfillReason").set(manager, "post-reset(reconnect)")
        field("historyBackfillActive").setBoolean(manager, true)
        field("historyBackfillStartedAfterGlucoseId").setInt(manager, 650)
        field("historyStopBeforeId").setInt(manager, Int.MAX_VALUE)
        live(662)
        call("processRawRecords", session.subList(651, 663), false)
        call("finishHistoryBackfill", true, false)
        assertEquals("651 to 662", before + 12, rows.size)
    }

    @Test
    fun whetherARepairedReadingWasAtTheFloorSurvivesARestart() {
        val low = session.map { it.copy(iwNa = 3f, ibNa = 3f) }
        fun records(ids: IntRange) = ids.chunked(15).forEach { chunk -> call("processRawRecords", chunk.map(low::get), false) }
        call("processRawRecords", listOf(low[700]), true)
        val at = System.currentTimeMillis()
        records(677..700)
        records(0..676)
        call("finishHistoryBackfill", true, false)
        assertTrue(IntegratedStockBaseline.isAtFloor(ID, at))
        assertTrue(AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, ID).isEmpty())

        stop()
        (IntegratedStockBaseline::class.java.getDeclaredField("byKey").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
        start()

        assertTrue(IntegratedStockBaseline.isAtFloor(ID, at))
        assertTrue(IntegratedStockBaseline.stockAt(ID, at).isNaN())
    }

    @Test
    fun aRepairThatCouldNotBeStoredIsNotForgotten() {
        live(700)
        pulled(677..700)
        roomWorks = false
        pulled(0..676)
        roomWorks = true
        assertEquals(23, AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, ID).size)
        live(701)
        assertTrue(AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, ID).isEmpty())
        assertEquals(complete.getValue(690), rows.values.elementAt(rows.size - 1 - (701 - 690)), 0.1f)
    }

    @Test
    fun aNewSensorWithoutACodeDoesNotKeepThePreviousOne() {
        followed(699)
        AnytimeRegistry.addSensor(
            Applic.app, "SN9900000001", ADDRESS, "SN9900000001", connectNow = false, joinRunning = false,
        )
        assertEquals(null, field("qr").get(manager))
        AnytimeRegistry.reloadAndReconnect(Applic.app, ID)
        call("persistAlgorithmState")
        assertEquals("", AnytimeRegistry.loadQrContent(Applic.app, ID))
        assertEquals(0f, AnytimeRegistry.loadKValue(Applic.app, ID), 0f)
        assertEquals(0f, AnytimeRegistry.loadRValue(Applic.app, ID), 0f)
    }

    @Test
    fun reloadingWaitsForARunningCalculation() {
        followed(699)
        val lock = field("calibrationLock").get(manager)
        val reloading: Thread
        synchronized(lock) {
            reloading = thread { manager.restoreFromPersistence(Applic.app) }
            val deadline = System.currentTimeMillis() + 5_000
            while (reloading.state != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) Thread.sleep(5)
            assertEquals(Thread.State.BLOCKED, reloading.state)
        }
        reloading.join(5_000)
        assertFalse(reloading.isAlive)
    }

    @Test
    fun clearingWaitsForARunningCalculationSoThatItCannotUndoIt() {
        val applied = AnytimeReferenceCalibrationRecord(600, 1400, appliedGlucoseId = 600)
        field("referenceCalibrationRecords").set(manager, listOf(applied))
        followed(699)
        live(700)
        assertEquals(140f, newestRow().second, 6f)

        val lock = field("calibrationLock").get(manager)
        val clearing: Thread
        synchronized(lock) {
            // A calculation is under way with the fingerstick, and ends by installing its state.
            clearing = thread { manager.clearSensorCalibration() }
            val deadline = System.currentTimeMillis() + 5_000
            while (clearing.state != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) Thread.sleep(5)
            assertEquals(Thread.State.BLOCKED, clearing.state)
            AnytimeAlgorithm.catchUpCt3(
                ID, session.take(701) + session[701], AnytimeQr.parse("B120900000000128070X9")!!,
                AnytimeConstants.resolveFamily("SN9900000001"), listOf(applied),
            )
        }
        clearing.join(5_000)

        assertEquals(0, AnytimeAlgorithm.ct3ReferenceUsedAt(ID, 600))
        assertTrue(AnytimeRegistry.loadReferenceBgHistory(Applic.app, ID).isEmpty())
        live(701)
        assertTrue("${newestRow().second}", abs(newestRow().second - complete.getValue(701)) < 0.1f)
    }
}
