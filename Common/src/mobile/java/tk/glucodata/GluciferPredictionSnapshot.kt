package tk.glucodata

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import tk.glucodata.data.HistoryRepository
import tk.glucodata.data.journal.JournalRepository
import tk.glucodata.data.prediction.PredictionModelProfileStore
import tk.glucodata.data.prediction.PredictiveSimulationSettings
import tk.glucodata.settings.SettingsRegistry
import tk.glucodata.ui.GlucosePoint
import tk.glucodata.ui.buildPredictionSeriesForChart
import tk.glucodata.ui.buildSmoothedConsumerHistory
import tk.glucodata.ui.util.GlucoseFormatter
import tk.glucodata.ui.util.inDisplayUnit
import tk.glucodata.data.prediction.GlucosePredictionSeries
import java.util.Locale
import kotlin.math.round

/** Export the dashboard's curves as display data, never as measured glucose. */
object GluciferPredictionSnapshot {
    // The Glucifer receiver rejects an entire snapshot if a prediction starts outside this window.
    private const val BASELINE_MAX_AGE_MS = 120_000L

    @JvmStatic
    fun snapshotJson(context: Context, sensorId: String?, glucoseTime: Long): String = runBlocking(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("tk.glucodata_preferences", Context.MODE_PRIVATE)
        if (sensorId.isNullOrBlank() || !prefs.getBoolean("dashboard_predictive_simulation_enabled", true) ||
            System.currentTimeMillis() - glucoseTime > 600_000L) return@runBlocking "[]"
        val history = HistoryRepository().getHistoryForSensor(sensorId, glucoseTime - 3_600_000L)
            .filter { it.timestamp <= glucoseTime }
        val isMmol = Applic.unit == 1
        val unit = if (isMmol) "mmol/L" else "mg/dL"
        val minutes = DataSmoothing.localSmoothingMinutes(context)
        val points = prepareExportHistory(history, isMmol, minutes, DataSmoothing.localCollapseMinutes(context),
            causal = DataSmoothing.useCausalFilter(context), glucoseTime = glucoseTime)
        val baseline = points.lastOrNull()?.timestamp ?: return@runBlocking "[]"
        val horizon = prefs.getInt("dashboard_prediction_horizon_minutes", 120).coerceIn(30, 360)
        val journalEnabled = prefs.getBoolean("dashboard_journal_enabled", true)
        val repository = JournalRepository()
        // Read fresh on every live export so journal saves immediately affect the curves.
        val entries = if (journalEnabled) repository.getEntriesBetweenSnapshot(
            baseline - 36 * 3_600_000L, baseline + horizon * 60_000L
        ) else emptyList()
        val presets = if (journalEnabled) repository.getInsulinPresetsSnapshot().associateBy { it.id } else emptyMap()
        val defaultLow = GlucoseFormatter.displayFromMgDl(70f, isMmol)
        val defaultHigh = GlucoseFormatter.displayFromMgDl(180f, isMmol)
        val low = runCatching { Natives.targetlow() }.getOrDefault(defaultLow).takeIf { it > 0 } ?: defaultLow
        val high = runCatching { Natives.targethigh() }.getOrDefault(defaultHigh).takeIf { it > 0 } ?: defaultHigh
        val series = buildPredictionSeriesForChart(
            points, CurrentDisplaySource.resolveViewModeForSensor(sensorId), entries, presets, unit, low, high,
            simulationSettings(context, journalEnabled, horizon)
        )
        serialize(series, isMmol, glucoseTime)
    }

    internal fun simulationSettings(context: Context, journalEnabled: Boolean, horizon: Int): PredictiveSimulationSettings {
        val prefs = context.getSharedPreferences(SettingsRegistry.FILE, Context.MODE_PRIVATE)
        return PredictiveSimulationSettings(
            enabled = true,
            trendMomentumEnabled = prefs.getBoolean("dashboard_prediction_trend_momentum_enabled", true),
            horizonMinutes = horizon,
            foodMacrosEnabled = journalEnabled && prefs.getBoolean("dashboard_journal_food_macros_enabled", false),
            modelProfile = PredictionModelProfileStore.load(prefs),
            adaptive = SettingsRegistry.PREDICTION_ADAPTIVE.readBool(context)
        )
    }

    internal fun prepareHistory(history: List<GlucosePoint>, isMmol: Boolean, minutes: Int,
        collapseMinutes: Int, causal: Boolean = false) =
        buildSmoothedConsumerHistory(history.inDisplayUnit(isMmol), minutes,
            evaluationCollapseMinutes = collapseMinutes, causal = causal, isMmol = isMmol)

    internal fun prepareExportHistory(history: List<GlucosePoint>, isMmol: Boolean, minutes: Int,
        collapseMinutes: Int, causal: Boolean, glucoseTime: Long): List<GlucosePoint> {
        fun isFresh(point: GlucosePoint?) = point != null && glucoseTime - point.timestamp in 0..BASELINE_MAX_AGE_MS
        // Missing real readings must not be mistaken for the delay from closing a thinning bucket.
        if (!isFresh(history.lastOrNull())) return emptyList()
        val prepared = prepareHistory(history, isMmol, minutes, collapseMinutes, causal)
        if (isFresh(prepared.lastOrNull())) return prepared
        if (collapseMinutes <= 0) return emptyList()
        // Keep the configured smoothing and actual timestamps, but use unthinned history when
        // the most recent completed bucket would make the receiver reject the live snapshot.
        return prepareHistory(history, isMmol, minutes, 0, causal).takeIf { isFresh(it.lastOrNull()) }.orEmpty()
    }

    internal fun serialize(series: List<GlucosePredictionSeries>, isMmol: Boolean, glucoseTime: Long): String =
        JSONArray().apply {
            // A secondary lane can lack recent samples even when the primary lane is fresh.
            series.filter { curve -> curve.points.firstOrNull()?.let {
                glucoseTime - it.timestamp in 0..BASELINE_MAX_AGE_MS
            } == true }.forEach { curve ->
                put(JSONObject().put("kind", curve.kind.name.lowercase(Locale.ROOT))
                    .put("points", JSONArray().apply {
                        curve.points.forEach { point ->
                            put(JSONObject().put("time_ms", point.timestamp)
                                .put("mgdl", round((if (isMmol) GlucoseFormatter.mmolToMg(point.value) else point.value).toDouble() * 10.0) / 10.0))
                        }
                    }))
            }
        }.toString()
}
