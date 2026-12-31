package tk.glucodata.drivers.sibionics.adaptive3

import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import tk.glucodata.drivers.sibionics.SibionicsSensorObservation
import tk.glucodata.drivers.sibionics.SibionicsSensitivity

/**
 * First-principles, vendor-free physical front end for Sibionics sensors.
 *
 * Converts raw minute-level electrode telemetry (`rawMmol`, `temperatureC`,
 * `index`, QR/manual `factorySensitivity`) into an absolute-scale
 * [SibionicsSensorObservation] without calling any vendor algorithm core.
 *
 * Physical model:
 * 1. Linear Arrhenius-style temperature compensation around nominal skin
 *    temperature (`34.5 °C`, `+3 %/°C` bounded to `[0.80, 1.25]`).
 * 2. Constant electrode scale:
 *    - `v1.1.6A`-family sensors (EU, Hematonix, Sibionics 2) apply the decoded
 *      QR/manual factory sensitivity directly.
 *    - `v1.1.5G`-family sensors (GS1 CN, GS3, GS1 Pro CN, GS3 CN) exhibit a
 *      constant `~1/1.40` slope across multi-week wears independent of the
 *      short-code sensitivity token; any per-sensor residual is left to user
 *      reference anchors in the downstream Bayesian filter.
 * 3. Saturating additive zero-current baseline decay over wear life:
 *    `b_age(day) = bInf - (bInf - b0) * exp(-day / tauDays)`, capturing the
 *    electrode background-current settling observed across full 11–14 day
 *    wears without amplifying late-wear meal excursions.
 * 4. Smooth online zero-current depression state `b_dep(t)` for severe
 *    Day-0 wet-in / zero-current collapse:
 *    - Only engages when the uncompensated baseline estimate `u_base` drops
 *      below an age-dependent collapse gate (`2.65 mmol/L` on Day 0 decaying
 *      to `1.95 mmol/L` on settled days), so clinical hypoglycaemia
 *      (`2.2–3.9 mmol/L` on settled days, `>= 2.7 mmol/L` on Day 0) receives
 *      zero lift and is never masked.
 *    - Ramps smoothly using a cubic Hermite severity weight, holds steady
 *      while the electrode stays pinned near zero current (avoiding wall-clock
 *      drift during multi-hour wet-in), and releases cleanly on rebound
 *      without vendor cliff-drops or recovery overshoots.
 * 5. Honest telemetry quality flags for warm-up, active wet-in / depression
 *    recovery, low current, extreme temperature and single-minute raw spikes,
 *    scaling downstream credible-band width proportionally to `b_dep`.
 */
internal class SibionicsOpenFrontEnd(
    factorySensitivity: Float = DEFAULT_FACTORY_SENSITIVITY,
    usesV116AScale: Boolean = false,
) {
    private var factorySensitivity: Float = normalizeSensitivity(factorySensitivity)
    private var usesV116AScale: Boolean = usesV116AScale
    private var lastRawMmol: Float = Float.NaN
    private var lastIndex: Int = -1
    private var depressionOffsetMmol: Double = 0.0

    var latestObservation: SibionicsSensorObservation? = null
        private set

    val latestDepressionOffsetMmol: Float
        get() = depressionOffsetMmol.toFloat()

    fun configure(factorySensitivity: Float, usesV116AScale: Boolean) {
        val normalized = normalizeSensitivity(factorySensitivity)
        if (
            normalized.toRawBits() == this.factorySensitivity.toRawBits() &&
            usesV116AScale == this.usesV116AScale
        ) {
            return
        }
        this.factorySensitivity = normalized
        this.usesV116AScale = usesV116AScale
        reset()
    }

    fun reset() {
        lastRawMmol = Float.NaN
        lastIndex = -1
        depressionOffsetMmol = 0.0
        latestObservation = null
    }

    fun process(
        rawMmol: Float,
        temperatureC: Float,
        index: Int,
    ): SibionicsSensorObservation? {
        if (!rawMmol.isFinite() || rawMmol <= 0f || index < 1) {
            latestObservation = null
            return null
        }

        val dtMinutes = when {
            lastIndex < 1 -> 1.0
            index > lastIndex -> (index - lastIndex).coerceAtMost(MAX_DT_MINUTES).toDouble()
            else -> 0.0
        }

        val day = index.toDouble() / MINUTES_PER_DAY
        val tempCorrection = if (temperatureC.isFinite()) {
            (1.0 + TEMP_COEFF_PER_C * (REFERENCE_TEMP_C - temperatureC.toDouble()))
                .coerceIn(MIN_TEMP_CORRECTION, MAX_TEMP_CORRECTION)
                .toFloat()
        } else {
            1.0f
        }

        val effectiveScale = if (usesV116AScale) factorySensitivity else GS1_NOMINAL_SCALE
        val chemicalMmol = (rawMmol * tempCorrection) / effectiveScale
        val b0 = if (usesV116AScale) V116A_INITIAL_BASELINE_MMOL else GS1_INITIAL_BASELINE_MMOL
        val ageBaselineOffset = (
            ASYMPTOTIC_BASELINE_MMOL -
                (ASYMPTOTIC_BASELINE_MMOL - b0) * exp(-day / BASELINE_TAU_DAYS)
            )
        val uncompensatedBase = chemicalMmol.toDouble() + ageBaselineOffset

        if (dtMinutes > 0.0) {
            updateDepressionOffset(
                uncompensatedBase = uncompensatedBase,
                day = day,
                dtMinutes = dtMinutes,
            )
        }

        val totalCompensation = (ageBaselineOffset + depressionOffsetMmol).toFloat()
        val calibratedMmol = (uncompensatedBase + depressionOffsetMmol)
            .toFloat()
            .coerceIn(MIN_OBSERVATION_MMOL, MAX_OBSERVATION_MMOL)

        val qualityFlags = evaluateQualityFlags(
            rawMmol = rawMmol,
            chemicalMmol = chemicalMmol,
            temperatureC = temperatureC,
            index = index,
            day = day,
            depressionOffset = depressionOffsetMmol,
        )

        lastRawMmol = rawMmol
        lastIndex = index

        val observation = SibionicsSensorObservation(
            calibratedMmol = calibratedMmol,
            chemicalMmol = chemicalMmol,
            sensorStateCompensationMmol = totalCompensation,
            qualityFlags = qualityFlags,
            factorySensitivity = factorySensitivity,
            activeSensitivity = effectiveScale,
            sensorAgeMinutes = index,
            family = FAMILY_OPEN_V3,
        )
        latestObservation = observation
        return observation
    }

    private fun updateDepressionOffset(
        uncompensatedBase: Double,
        day: Double,
        dtMinutes: Double,
    ) {
        val wetInWeight = exp(-day / WET_IN_GATE_TAU_DAYS)
        val engageThreshold = SETTLED_ENGAGE_THRESHOLD_MMOL +
            (WET_IN_ENGAGE_THRESHOLD_MMOL - SETTLED_ENGAGE_THRESHOLD_MMOL) * wetInWeight

        // Keep the wet-in basal floor active while a deep depression persists so
        // multi-hour Day-0 flatlines do not sink prematurely with wall-clock time.
        val activeWeight = max(wetInWeight, min(1.0, depressionOffsetMmol / DEPRESSION_HOLD_SCALE_MMOL))
        val activeFloor = SETTLED_RECOVERY_FLOOR_MMOL +
            (WET_IN_RECOVERY_FLOOR_MMOL - SETTLED_RECOVERY_FLOOR_MMOL) * activeWeight

        if (uncompensatedBase < engageThreshold) {
            val depth = min(1.0, (engageThreshold - uncompensatedBase) / COLLAPSE_DEPTH_SPAN_MMOL)
            val smoothSeverity = depth * depth * (3.0 - 2.0 * depth)
            val fullDeficit = max(0.0, activeFloor - uncompensatedBase)
            val target = min(MAX_DEPRESSION_OFFSET_MMOL, fullDeficit * smoothSeverity)

            val tau = if (target > depressionOffsetMmol) {
                DEPRESSION_TAU_UP_BASE_MIN / (DEPRESSION_TAU_UP_MIN_GAIN + DEPRESSION_TAU_UP_SPAN_GAIN * smoothSeverity)
            } else {
                DEPRESSION_TAU_HOLD_MIN
            }
            val alpha = 1.0 - exp(-dtMinutes / tau)
            depressionOffsetMmol += alpha * (target - depressionOffsetMmol)
        } else if (depressionOffsetMmol > 0.0) {
            // Once uncompensatedBase is back above engageThreshold, the electrode is no
            // longer in zero-current collapse and may be reporting genuine hypoglycaemia.
            // Cap the residual depression offset immediately so it can never lift a low
            // reading above the Level-1 hypo boundary (3.85 mmol/L), and fade the
            // remainder quickly so sustained lows converge to their true level.
            val safeHeadroom = max(0.0, min(activeFloor, RELEASE_HYPO_CEILING_MMOL) - uncompensatedBase)
            depressionOffsetMmol = min(depressionOffsetMmol, safeHeadroom)
            if (depressionOffsetMmol > 0.0) {
                val excess = uncompensatedBase - engageThreshold
                val reboundFraction = min(1.0, excess / REBOUND_EXCESS_SPAN_MMOL)
                val tauRelease = DEPRESSION_TAU_RELEASE_SLOW_MIN *
                    (DEPRESSION_TAU_RELEASE_FAST_MIN / DEPRESSION_TAU_RELEASE_SLOW_MIN).pow(reboundFraction)
                val alpha = 1.0 - exp(-dtMinutes / tauRelease)
                depressionOffsetMmol *= (1.0 - alpha)
                if (depressionOffsetMmol < DEPRESSION_ZERO_EPSILON) {
                    depressionOffsetMmol = 0.0
                }
            }
        }
        depressionOffsetMmol = depressionOffsetMmol.coerceIn(0.0, MAX_DEPRESSION_OFFSET_MMOL)
    }

    private fun evaluateQualityFlags(
        rawMmol: Float,
        chemicalMmol: Float,
        temperatureC: Float,
        index: Int,
        day: Double,
        depressionOffset: Double,
    ): Int {
        var flags = 0
        if (index < WARMUP_MINUTES) flags = flags or FLAG_WARMUP
        if (chemicalMmol < LOW_SIGNAL_CHEMICAL_MMOL) flags = flags or FLAG_LOW_SIGNAL
        if (temperatureC.isFinite() && (temperatureC < MIN_VALID_TEMP_C || temperatureC > MAX_VALID_TEMP_C)) {
            flags = flags or FLAG_TEMP_OUT_OF_RANGE
        }
        if (lastIndex in 1 until index && index - lastIndex <= 2 && lastRawMmol.isFinite() && lastRawMmol > 0f) {
            val step = abs(rawMmol - lastRawMmol)
            if (step > max(SPIKE_ABS_FLOOR_MMOL, lastRawMmol * SPIKE_REL_FRACTION)) {
                flags = flags or FLAG_RAW_SPIKE
            }
        }
        if (
            (day < WET_IN_WINDOW_DAYS && chemicalMmol < WET_IN_CHEMICAL_THRESHOLD_MMOL) ||
            depressionOffset >= ACTIVE_DEPRESSION_FLAG_MMOL
        ) {
            flags = flags or FLAG_WET_IN_COLLAPSE
        }
        return flags
    }

    fun writeTo(output: DataOutputStream) {
        output.writeInt(SNAPSHOT_VERSION)
        output.writeFloat(factorySensitivity)
        output.writeBoolean(usesV116AScale)
        output.writeFloat(lastRawMmol)
        output.writeInt(lastIndex)
        output.writeDouble(depressionOffsetMmol)
    }

    fun readFrom(input: DataInputStream): Boolean {
        if (input.readInt() != SNAPSHOT_VERSION) return false
        val savedSensitivity = input.readFloat()
        val savedV116 = input.readBoolean()
        val savedLastRaw = input.readFloat()
        val savedLastIndex = input.readInt()
        val savedDepression = input.readDouble()
        if (!savedSensitivity.isFinite() || savedSensitivity !in SibionicsSensitivity.MIN_SENSITIVITY..SibionicsSensitivity.MAX_SENSITIVITY) {
            return false
        }
        if (savedLastIndex < -1) return false
        if (!savedLastRaw.isNaN() && (!savedLastRaw.isFinite() || savedLastRaw < 0f)) return false
        if (!savedDepression.isFinite() || savedDepression !in 0.0..MAX_DEPRESSION_OFFSET_MMOL) return false
        factorySensitivity = savedSensitivity
        usesV116AScale = savedV116
        lastRawMmol = savedLastRaw
        lastIndex = savedLastIndex
        depressionOffsetMmol = savedDepression
        latestObservation = null
        return true
    }

    companion object {
        const val FAMILY_OPEN_V3 = 300

        // Warning flags live in the low nibble (0x0F); severe flags live in 0x30
        // to match AdaptiveV2TelemetryModel's severity contract without coupling
        // to any vendor core.
        const val FLAG_WARMUP = 0x01
        const val FLAG_LOW_SIGNAL = 0x02
        const val FLAG_TEMP_OUT_OF_RANGE = 0x04
        const val FLAG_RAW_SPIKE = 0x08
        const val FLAG_WET_IN_COLLAPSE = 0x10

        internal const val GS1_NOMINAL_SCALE = 1.40f
        internal const val DEFAULT_FACTORY_SENSITIVITY = 1.27f

        private const val SNAPSHOT_VERSION = 2
        private const val MINUTES_PER_DAY = 1440.0
        private const val MAX_DT_MINUTES = 60
        private const val REFERENCE_TEMP_C = 34.5
        private const val TEMP_COEFF_PER_C = 0.03
        private const val MIN_TEMP_CORRECTION = 0.80
        private const val MAX_TEMP_CORRECTION = 1.25

        private const val ASYMPTOTIC_BASELINE_MMOL = 2.45
        private const val GS1_INITIAL_BASELINE_MMOL = -0.25
        private const val V116A_INITIAL_BASELINE_MMOL = 0.55
        private const val BASELINE_TAU_DAYS = 5.5

        // Smooth zero-current depression state parameters.
        private const val WET_IN_GATE_TAU_DAYS = 0.85
        private const val SETTLED_ENGAGE_THRESHOLD_MMOL = 1.95
        private const val WET_IN_ENGAGE_THRESHOLD_MMOL = 2.65
        private const val SETTLED_RECOVERY_FLOOR_MMOL = 2.60
        private const val WET_IN_RECOVERY_FLOOR_MMOL = 4.05
        private const val DEPRESSION_HOLD_SCALE_MMOL = 2.20
        private const val COLLAPSE_DEPTH_SPAN_MMOL = 1.20
        private const val MAX_DEPRESSION_OFFSET_MMOL = 3.40
        private const val DEPRESSION_TAU_UP_BASE_MIN = 55.0
        private const val DEPRESSION_TAU_UP_MIN_GAIN = 0.60
        private const val DEPRESSION_TAU_UP_SPAN_GAIN = 2.40
        private const val DEPRESSION_TAU_HOLD_MIN = 480.0
        private const val DEPRESSION_TAU_RELEASE_SLOW_MIN = 12.0
        private const val DEPRESSION_TAU_RELEASE_FAST_MIN = 5.0
        private const val RELEASE_HYPO_CEILING_MMOL = 3.85
        private const val REBOUND_EXCESS_SPAN_MMOL = 1.60
        private const val DEPRESSION_ZERO_EPSILON = 1e-4
        private const val ACTIVE_DEPRESSION_FLAG_MMOL = 0.40

        private const val MIN_OBSERVATION_MMOL = 0.5f
        private const val MAX_OBSERVATION_MMOL = 35.0f
        private const val WARMUP_MINUTES = 60
        private const val WET_IN_WINDOW_DAYS = 1.0
        private const val WET_IN_CHEMICAL_THRESHOLD_MMOL = 1.8f
        private const val LOW_SIGNAL_CHEMICAL_MMOL = 1.0f
        private const val MIN_VALID_TEMP_C = 10f
        private const val MAX_VALID_TEMP_C = 42f
        private const val SPIKE_ABS_FLOOR_MMOL = 2.5f
        private const val SPIKE_REL_FRACTION = 0.35f

        private fun normalizeSensitivity(value: Float): Float =
            value.takeIf(SibionicsSensitivity::isSupported) ?: DEFAULT_FACTORY_SENSITIVITY
    }
}
