package tk.glucodata.data.calibration

import android.content.Context
import androidx.annotation.StringRes
import tk.glucodata.R

object CalibrationDiagnosticNoteText {
    @JvmStatic
    fun resolve(context: Context?, note: String?): String {
        if (context == null || note.isNullOrEmpty()) return note.orEmpty()
        val resId = resource(note) ?: return note
        return context.getString(resId)
    }

    @StringRes
    private fun resource(note: String): Int? = when (note) {
        "Waiting for the next calibrated reading" -> R.string.calibration_diag_waiting_next_reading
        "Calibration disabled" -> R.string.calibration_diag_disabled
        "Add calibration points to see diagnostics" -> R.string.calibration_diag_add_points
        "Single-point offset calibration" -> R.string.calibration_diag_single_point
        "Recency-weighted OLS with local anchor snap" -> R.string.calibration_diag_recency_anchor
        "Recency-weighted OLS" -> R.string.calibration_diag_recency_ols
        "Median slope fallback to weighted offset" -> R.string.calibration_diag_median_fallback
        "Theil-Sen style median slope" -> R.string.calibration_diag_theil_sen
        "Median slope invalid, using weighted offset" -> R.string.calibration_diag_median_invalid
        "Robust model unavailable, using weighted offset" ->
            R.string.calibration_diag_robust_unavailable
        "Huber-style robust regression" -> R.string.calibration_diag_huber
        "Robust regression fallback to weighted offset" -> R.string.calibration_diag_robust_fallback
        "Elastic local interpolation blended with robust global trend" ->
            R.string.calibration_diag_elastic
        "Adaptive ensemble blend of sane/xDrip/robust/elastic" -> R.string.calibration_diag_adaptive
        else -> null
    }
}
