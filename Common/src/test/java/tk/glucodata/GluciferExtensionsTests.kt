package tk.glucodata

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GluciferExtensionsTests {
    private val now = 1788650000000L

    @Test fun backfillUsesExchangeFiltersWithoutThinningOrFillingMissingRaw() {
        for (mmol in listOf(false, true)) {
            val scale = if (mmol) 18.0182f else 1f
            val points = (0..20).map { i ->
                GlucosePoint(now + i * 60000L, (if (i == 12) 160f else 100f) / scale,
                    if (i == 8) 0f else (90f + i) / scale)
            }
            for (causal in listOf(false, true)) {
                val filtered = if (causal) DataSmoothing.smoothNativePointsCausal(points, 5, false, scale)
                    else DataSmoothing.smoothNativePoints(points, 5, false)
                val actual = GluciferHistory.calibrated(points, "sensor", 0, mmol, 5, causal)
                assertEquals(points.map { it.timestamp }, actual.map { it.timestamp })
                filtered.zip(actual).forEach { (expected, sent) -> assertEquals(expected.value * scale, sent.value, .001f) }
                assertFalse(GluciferHistory.calibrated(points, "sensor", 1, mmol, 5, causal)
                    .any { it.timestamp == points[8].timestamp })
            }
        }
    }

    @Test fun `QR accepts only a bounded HTTPS webhook URL without embedded credentials`() {
        assertEquals("https://ha.example/api/webhook/abc-def", GluciferSetup.parseQr(" https://ha.example/api/webhook/abc-def\n"))
        assertEquals("https://ha.example:8123", GluciferSetup.hostLabel("https://ha.example:8123/api/webhook/secret"))
        for (url in listOf("http://ha.example/api/webhook/secret", "javascript:alert(1)", "https://user:password@ha.example/api/webhook/secret", "https://ha.example/api/webhook/a?secret=b", "https://ha.example/api/webhook/a#x", "https://ha.example/api/webhook/a/another", "https://ha.example/not-a-webhook", "x".repeat(2049))) {
            assertNull(url, GluciferSetup.parseQr(url))
        }
    }

    @Test fun calibratedHistoryKeepsOneLaneAndNeverSubstitutesMissingRaw() {
        CalibrationAccess.register(object : CalibrationProvider {
            override fun hasActiveCalibration(isRawMode: Boolean, sensorId: String?) = true
            override fun getCalibratedValue(value: Float, timestamp: Long, isRawMode: Boolean,
                emitDiagnostics: Boolean, sensorId: String?) = value + 20f
        })
        try {
            val points = listOf(GlucosePoint(now - 300000, 100f, 90f), GlucosePoint(now, 100f, 0f))
            val auto = GluciferHistory.calibrated(points, "sensor", 0, false)
            assertEquals(listOf(120f, 120f), auto.map { it.value })
            assertEquals(110f, GluciferHistory.calibrated(points, "sensor", 1, false).single().value)
        } finally { CalibrationAccess.unregisterForTests() }
    }

    @Test fun receiverChangesInvalidateReceiptsAndPreserveExchangedRawPrimary() {
        val dest = OutboundApiSettings.createDestination(OutboundApiSettings.PRESET_GLUCIFER)
            .copy(enabled = true, url = "https://ha.example/api/webhook/old")
        val stored = JSONObject().put("receiver", dest.url).put("journal", true)
        assertSame(stored, GluciferSender.forReceiver(stored, dest))
        assertNull(GluciferSender.forReceiver(stored, dest.copy(url = dest.url + "new")))
        assertFalse(dest.copy(url = dest.url.replace("https:", "http:")).isReady())
        val raw = OutboundApi.Reading("id", "", "sensor", "120", 120.0, 120, 140f, 140, 120f, 0f, 0, "", 0f, now, 0, 0, false)
        val auto = raw.copy(mgdl = 140)
        assertSame(raw, GluciferSender.selectReading(raw, auto, now, 300000))
        assertNull(GluciferSender.selectReading(raw, null, now + 300001, 300000))
    }

    @Test fun `history batches are ordered bounded and contain no alert or live fields`() {
        val points = (1..400).reversed().map { GlucosePoint(now - it * 60000L, 123f, 110f) }
        val batch = GluciferHistory.build("phone", points, 0, now, now)!!
        val readings = batch.getJSONArray("readings")
        assertEquals(256, readings.length())
        assertEquals(now - 400 * 60000L, readings.getJSONObject(0).getLong("time_ms"))
        assertFalse(batch.has("alerts"))
        assertFalse(batch.has("fields"))
        assertEquals(123.0, readings.getJSONObject(0).getDouble("mgdl"), 0.0)
        val restored = JSONObject(batch.toString())
        assertEquals(batch.toString(), restored.toString())
    }

    @Test fun `history excludes future expired already acknowledged and invalid points`() {
        val points = listOf(GlucosePoint(now + 1, 123f, 0f), GlucosePoint(now - GluciferHistory.RETENTION_MS - 1, 123f, 0f), GlucosePoint(now - 100, Float.NaN, 0f), GlucosePoint(now - 90, -1f, 0f), GlucosePoint(now - 80, 140f, 130f), GlucosePoint(now - 80, 140f, 130f))
        val batch = GluciferHistory.build("phone", points, now - 1000, now, now)!!
        assertEquals(1, batch.getJSONArray("readings").length())
        assertEquals(140.0, batch.getJSONArray("readings").getJSONObject(0).getDouble("mgdl"), 0.0)
        assertNull(GluciferHistory.build("phone", points, now - 80, now, now))
    }

    @Test fun `history cursor advances only for matching durable batch acknowledgement`() {
        val batch = GluciferHistory.build("phone", listOf(GlucosePoint(now - 60000, 123f, 0f)), 0, now, now)!!
        val ack = JSONObject().put("schema_version", 2).put("type", "history").put("source_id", "phone").put("batch_id", batch.getString("batch_id")).put("status", "accepted").put("through_ms", now - 60000)
        assertTrue(GluciferHistory.acknowledged(ack.toString(), batch))
        assertFalse(GluciferHistory.acknowledged("", batch))
        ack.put("batch_id", "other")
        assertFalse(GluciferHistory.acknowledged(ack.toString(), batch))
        ack.put("batch_id", batch.getString("batch_id")).put("through_ms", now)
        assertFalse(GluciferHistory.acknowledged(ack.toString(), batch))
    }

    @Test fun `version two preserves optional warmup boolean and mandatory glucose`() {
        val body = GluciferPayload.build("phone", 1, now, now, 123, setOf("sensor_started_ms", "sensor_warmup"), mapOf("sensor_started_ms" to now - 3600000, "sensor_warmup" to false), emptyMap(), 2)
        assertEquals(2, body.getInt("schema_version"))
        assertEquals(false, body.getJSONObject("fields").get("sensor_warmup"))
        assertEquals(now - 3600000, body.getJSONObject("fields").getLong("sensor_started_ms"))
        assertEquals(123, body.getJSONObject("glucose").getInt("mgdl"))
        assertFalse(GluciferPayload.defaults.contains("sensor_warmup"))
        assertFalse(OutboundApiSettings.createDestination(OutboundApiSettings.PRESET_GLUCIFER).gluciferHistory)
    }
}

class GluciferHistoryLedgerTests {
    private val now = 1788650000000L
    private fun point(time: Long) = GlucosePoint(time, 123f, 0f)

    @Test fun `hourly rescans skip delivered history and live readings after restart`() {
        val state = JSONObject()
        val points = listOf(point(now - 120000), point(now))
        GluciferHistoryLedger.acknowledge(state, points.map { it.timestamp }, now)
        val restored = JSONObject(state.toString())
        assertTrue(GluciferHistoryLedger.unseen(restored, points).isEmpty())
        val late = point(now - 60000)
        assertEquals(listOf(late), GluciferHistoryLedger.unseen(restored, points + late))
    }

    @Test fun `old acknowledged cursor is preserved when migrating`() {
        val state = JSONObject().put("cursor", now - 60000).put("refresh_at", now - 1)
        val latest = point(now)
        assertEquals(listOf(latest), GluciferHistoryLedger.unseen(state,
            listOf(point(now - 120000), point(now - 60000), latest)))
    }

    @Test fun `ledger stays bounded without replaying the dropped prefix`() {
        val state = JSONObject()
        val stamps = (0..20165).map { now - it * 1000L }
        GluciferHistoryLedger.acknowledge(state, stamps, now)
        assertEquals(20160, state.getJSONArray("acknowledged").length())
        assertTrue(GluciferHistoryLedger.unseen(state, stamps.map { point(it) }).isEmpty())
        GluciferHistoryLedger.acknowledge(state, emptyList(), now + GluciferHistory.RETENTION_MS + 1)
        assertEquals(0, state.getJSONArray("acknowledged").length())
    }
}

class GluciferBackfillStatusTests {
    @Test fun `unacknowledged transitions are reconciled even if the desired state returns to its old value`() {
        val state = JSONObject().put("backfill_active", true)
        assertFalse(GluciferBackfillStatus.needsReport(state, true))
        assertTrue(GluciferBackfillStatus.needsReport(state, false))
        state.put("status_pending", GluciferBackfillStatus.build("phone", false))
        assertTrue(GluciferBackfillStatus.needsReport(state, true))
    }

    @Test fun `older receivers do not get unsupported status messages`() {
        assertFalse(GluciferBackfillStatus.supported("{}"))
        assertTrue(GluciferBackfillStatus.supported("{\"capabilities\":[\"backfill_status\"]}"))
    }

    @Test fun `transition acknowledgement must match identity and boolean state`() {
        val payload = GluciferBackfillStatus.build("phone", true)
        val ack = JSONObject(payload.toString()).put("status", "accepted")
        assertTrue(GluciferBackfillStatus.acknowledged(ack.toString(), payload))
        ack.put("active", false)
        assertFalse(GluciferBackfillStatus.acknowledged(ack.toString(), payload))
        ack.put("active", true).put("status_id", "wrong")
        assertFalse(GluciferBackfillStatus.acknowledged(ack.toString(), payload))
        assertFalse(payload.has("glucose"))
        assertFalse(payload.has("alerts"))
    }
}
