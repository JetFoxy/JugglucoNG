package tk.glucodata

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Historical glucose has its own receipt and never carries alert episodes. */
internal object GluciferHistory {
    const val RETENTION_MS = 7 * 86400000L
    const val BATCH_SIZE = 256

    /** Calibrate the selected measurement lane at each sample time, in the app's display unit. */
    fun measured(sensor: String, since: Long, forExchange: Boolean): List<GlucosePoint> {
        if (sensor.isBlank()) return emptyList()
        val mode = CurrentDisplaySource.resolveViewModeForSensor(sensor)
        val mmol = Applic.unit == 1
        val minutes = if (forExchange) DataSmoothing.exchangeSmoothingMinutes(Applic.app) else 0
        val causal = minutes > 0 && DataSmoothing.useCausalFilter(Applic.app)
        val lookback = if (causal) CausalGlucoseFilter.WINDOW_MS else minutes * 30_000L
        val points = NotificationHistorySource.getDisplayHistory(since - lookback, mmol, sensor)
        return calibrated(points, sensor, mode, mmol, minutes, causal).filter { it.timestamp >= since }
    }

    internal fun calibrated(points: List<GlucosePoint>, sensor: String, mode: Int, mmol: Boolean,
        minutes: Int = 0, causal: Boolean = false): List<GlucosePoint> {
        val scoped = points.filter { it.sensorSerial == null || SensorIdentity.matches(it.sensorSerial, sensor) }
        // Keep the exchange filter's context across batch boundaries, without display thinning.
        val processed = CurrentDisplaySource.prepareRecentPointsForCurrent(
            scoped, current = null, historyStart = 0L, viewMode = mode, smoothAllData = minutes > 0,
            smoothingMinutes = minutes, collapseChunks = false, causal = causal,
            mgdlPerUnit = if (mmol) 18.0182f else 1f
        ).processed
        return processed.mapIndexedNotNull { index, point ->
            val original = scoped[index]
            val base = if (mode == 1 || mode == 3) original.rawValue else original.value
            if (!base.isFinite() || base <= 0f) return@mapIndexedNotNull null
            val value = CurrentDisplaySource.resolveDisplayValuesForPoint(point, mode, mmol, sensor).primaryValue
            GlucosePoint(point.timestamp, if (mmol) value * 18.0182f else value).takeIf { it.value.isFinite() && it.value > 0f }
        }
    }

    fun build(sourceId: String, points: List<GlucosePoint>, afterMs: Long, throughMs: Long, nowMs: Long): JSONObject? {
        val readings = points.asSequence()
            .filter { it.timestamp > afterMs && it.timestamp >= nowMs - RETENTION_MS && it.timestamp <= throughMs }
            .map { it.timestamp to it.value }
            .filter { (_, value) -> value.isFinite() && value > 0 && value <= 1000 }
            .sortedBy { it.first }.distinctBy { it.first }.take(BATCH_SIZE).toList()
        if (readings.isEmpty()) return null
        return JSONObject().put("schema_version", 2).put("type", "history")
            .put("source_id", sourceId).put("batch_id", UUID.randomUUID().toString())
            .put("readings", JSONArray().apply { readings.forEach { (time, value) -> put(JSONObject().put("time_ms", time).put("mgdl", value)) } })
    }

    fun through(payload: JSONObject): Long = payload.getJSONArray("readings").let { it.getJSONObject(it.length() - 1).getLong("time_ms") }

    fun acknowledged(body: String, payload: JSONObject): Boolean = runCatching {
        val ack = JSONObject(body)
        val receiptTime = ack.opt("through_ms")
        ack.opt("schema_version") == 2 && ack.optString("type") == "history" &&
            ack.optString("source_id") == payload.getString("source_id") &&
            ack.optString("batch_id") == payload.getString("batch_id") &&
            ack.optString("status") == "accepted" && receiptTime is Number &&
            receiptTime.toDouble() == through(payload).toDouble()
    }.getOrDefault(false)
}

/** Remember delivered timestamps across rescans, bounded like the receiver's history. */
internal object GluciferHistoryLedger {
    private const val LIMIT = 20160

    private fun initialize(state: JSONObject) {
        if (!state.has("acknowledged")) {
            // Older versions only retained a cursor. Do not replay that acknowledged prefix.
            state.put("acknowledged", JSONArray()).put("floor", state.optLong("cursor", 0L))
        }
    }

    private fun timestamps(state: JSONObject): Set<Long> {
        val array = state.getJSONArray("acknowledged")
        return (0 until array.length()).mapTo(mutableSetOf()) { array.getLong(it) }
    }

    fun unseen(state: JSONObject, points: List<GlucosePoint>): List<GlucosePoint> {
        initialize(state)
        val acknowledged = timestamps(state)
        val floor = state.optLong("floor", 0L)
        return points.filter { it.timestamp > floor && it.timestamp !in acknowledged }
    }

    fun acknowledge(state: JSONObject, delivered: Iterable<Long>, nowMs: Long) {
        initialize(state)
        var floor = maxOf(state.optLong("floor", 0L), nowMs - GluciferHistory.RETENTION_MS)
        val all = (timestamps(state) + delivered).filter { it > floor }.sorted()
        if (all.size > LIMIT) floor = maxOf(floor, all[all.size - LIMIT - 1])
        state.put("floor", floor)
        state.put("acknowledged", JSONArray(all.takeLast(LIMIT)))
    }
}

internal object GluciferBackfillStatus {
    fun needsReport(state: JSONObject, active: Boolean): Boolean =
        state.opt("backfill_active") != active || state.has("status_pending")

    fun build(sourceId: String, active: Boolean): JSONObject = JSONObject()
        .put("schema_version", 2).put("type", "backfill_status")
        .put("source_id", sourceId).put("status_id", UUID.randomUUID().toString()).put("active", active)

    fun supported(receipt: String): Boolean = runCatching {
        val capabilities = JSONObject(receipt).optJSONArray("capabilities") ?: return false
        (0 until capabilities.length()).any { capabilities.optString(it) == "backfill_status" }
    }.getOrDefault(false)

    fun acknowledged(receipt: String, payload: JSONObject): Boolean = runCatching {
        val ack = JSONObject(receipt)
        ack.opt("schema_version") == 2 && ack.optString("type") == "backfill_status" &&
            ack.optString("source_id") == payload.getString("source_id") &&
            ack.optString("status_id") == payload.getString("status_id") &&
            ack.opt("active") == payload.get("active") && ack.optString("status") == "accepted"
    }.getOrDefault(false)
}
