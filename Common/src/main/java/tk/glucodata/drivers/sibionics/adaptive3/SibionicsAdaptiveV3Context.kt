package tk.glucodata.drivers.sibionics.adaptive3

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import tk.glucodata.drivers.sibionics.SibionicsSensorObservation
import tk.glucodata.drivers.sibionics.adaptive2.AdaptiveV2Diagnostics
import tk.glucodata.drivers.sibionics.adaptive2.AdaptiveV2ObservationModel
import tk.glucodata.drivers.sibionics.adaptive2.AdaptiveV2Reference
import tk.glucodata.drivers.sibionics.adaptive2.ProbabilisticGlucoseEstimate
import tk.glucodata.drivers.sibionics.adaptive2.SibionicsAdaptiveV2Context

/**
 * Vendor-free Adaptive V3 pipeline for Sibionics sensors.
 *
 * Composes [SibionicsOpenFrontEnd] (first-principles temperature compensation,
 * electrode scaling, saturating additive zero-current baseline decay, smooth
 * online zero-current depression recovery and open quality flags) directly
 * with Glucy's open probabilistic IMM EKF ([SibionicsAdaptiveV2Context]). No
 * vendor algorithm core is imported, instantiated or consulted at any stage.
 *
 * Front-end uncertainty is added in quadrature to the EKF's posterior bounds
 * and scales smoothly with the active depression offset so calm settled
 * periods stay tight while wet-in / zero-current recovery widens honestly.
 */
internal class SibionicsAdaptiveV3Context {
    private val frontEnd = SibionicsOpenFrontEnd()
    private val estimator = SibionicsAdaptiveV2Context()
    private var configuredSensitivity = SibionicsOpenFrontEnd.DEFAULT_FACTORY_SENSITIVITY
    private var configuredV116AScale = false
    private var configuredCalibrationEnabled = false
    private var hasReferenceAnchor = false
    private var lastFrontEndSigmaMmol = UNCALIBRATED_FRONT_END_SIGMA_MMOL
    private var latestAdjustedEstimate: ProbabilisticGlucoseEstimate? = null

    fun configure(
        sensitivity: Float,
        usesV116AScale: Boolean,
        calibrationEnabled: Boolean = false,
    ) {
        val changed =
            sensitivity.toRawBits() != configuredSensitivity.toRawBits() ||
                usesV116AScale != configuredV116AScale ||
                calibrationEnabled != configuredCalibrationEnabled
        configuredSensitivity = sensitivity
        configuredV116AScale = usesV116AScale
        configuredCalibrationEnabled = calibrationEnabled
        frontEnd.configure(sensitivity, usesV116AScale)
        estimator.configure(sensitivity)
        if (changed) {
            reset()
        }
    }

    fun reset() {
        frontEnd.reset()
        estimator.reset()
        hasReferenceAnchor = false
        lastFrontEndSigmaMmol = UNCALIBRATED_FRONT_END_SIGMA_MMOL
        latestAdjustedEstimate = null
    }

    fun enableDiagnostics(capacity: Int) = estimator.enableDiagnostics(capacity)

    fun diagnostics(): List<AdaptiveV2Diagnostics> = estimator.diagnostics()

    fun diagnosticsCsv(): String = estimator.diagnosticsCsv()

    fun latestEstimate(): ProbabilisticGlucoseEstimate? = latestAdjustedEstimate

    fun latestDiagnostics(): AdaptiveV2Diagnostics? = estimator.latestDiagnostics()

    fun latestObservation(): SibionicsSensorObservation? = frontEnd.latestObservation

    fun latestReferenceShiftMmol(): Float = estimator.latestReferenceShiftMmol()

    fun probabilityBelow(thresholdMmol: Float): Float {
        val estimate = latestAdjustedEstimate ?: return Float.NaN
        if (!thresholdMmol.isFinite() || !estimate.isUsable) return Float.NaN
        val half90 = max(
            (estimate.upper90Mmol - estimate.lower90Mmol) * 0.5f,
            MIN_SIGMA_MMOL * Z_90,
        )
        val sigma = (half90 / Z_90).toDouble()
        val z = (thresholdMmol.toDouble() - estimate.glucoseMmol.toDouble()) / (sigma * SQRT_2)
        return (0.5 * (1.0 + erfApprox(z))).toFloat().coerceIn(0f, 1f)
    }

    fun continuationIndex(): Int? = estimator.continuationIndex()

    fun process(
        rawMmol: Float,
        temperatureC: Float,
        impedance: Float,
        index: Int,
        eventTimeMs: Long,
        references: List<AdaptiveV2Reference> = emptyList(),
        stockComparisonMmol: Float = Float.NaN,
        adaptiveV1ComparisonMmol: Float = Float.NaN,
    ): ProbabilisticGlucoseEstimate? {
        val observation = frontEnd.process(
            rawMmol = rawMmol,
            temperatureC = temperatureC,
            index = index,
        ) ?: run {
            latestAdjustedEstimate = null
            return null
        }
        val rawEstimate = estimator.process(
            observation = observation,
            temperatureC = temperatureC,
            impedance = impedance,
            eventTimeMs = eventTimeMs,
            references = references,
            stockComparisonMmol = stockComparisonMmol,
            adaptiveV1ComparisonMmol = adaptiveV1ComparisonMmol,
        ) ?: run {
            latestAdjustedEstimate = null
            return null
        }
        if (abs(estimator.latestReferenceShiftMmol()) > 1e-6f) {
            hasReferenceAnchor = true
        }
        val frontEndSigma = frontEndUncertaintySigma(
            qualityFlags = observation.qualityFlags,
            depressionOffsetMmol = frontEnd.latestDepressionOffsetMmol,
        )
        lastFrontEndSigmaMmol = frontEndSigma
        val adjusted = inflateEstimate(rawEstimate, frontEndSigma)
        latestAdjustedEstimate = adjusted
        return adjusted
    }

    private fun frontEndUncertaintySigma(
        qualityFlags: Int,
        depressionOffsetMmol: Float,
    ): Float {
        var variance = (
            if (hasReferenceAnchor) ANCHORED_FRONT_END_SIGMA_MMOL else UNCALIBRATED_FRONT_END_SIGMA_MMOL
            ).let { it * it }
        if (depressionOffsetMmol > 0f) {
            val depressionSigma = depressionOffsetMmol * DEPRESSION_SIGMA_PER_MMOL
            variance += depressionSigma * depressionSigma
        }
        if (qualityFlags and SibionicsOpenFrontEnd.FLAG_WET_IN_COLLAPSE != 0) {
            variance += WET_IN_EXTRA_SIGMA_MMOL * WET_IN_EXTRA_SIGMA_MMOL
        }
        if (qualityFlags and WARNING_FLAG_MASK != 0) {
            variance += WARNING_EXTRA_SIGMA_MMOL * WARNING_EXTRA_SIGMA_MMOL
        }
        return sqrt(variance.toDouble()).toFloat()
    }

    private fun inflateEstimate(
        estimate: ProbabilisticGlucoseEstimate,
        frontEndSigma: Float,
    ): ProbabilisticGlucoseEstimate {
        if (!estimate.isUsable) return estimate
        val floor = AdaptiveV2ObservationModel.MIN_GLUCOSE.toFloat()
        val ceiling = AdaptiveV2ObservationModel.MAX_GLUCOSE.toFloat()
        val extraHalf90 = Z_90 * frontEndSigma
        val lowHalf = max(0f, estimate.glucoseMmol - estimate.lower90Mmol)
        val highHalf = max(0f, estimate.upper90Mmol - estimate.glucoseMmol)
        val widenedLow = (estimate.glucoseMmol - hypot(lowHalf.toDouble(), extraHalf90.toDouble()).toFloat())
            .coerceIn(floor, estimate.glucoseMmol)
        val widenedHigh = (estimate.glucoseMmol + hypot(highHalf.toDouble(), extraHalf90.toDouble()).toFloat())
            .coerceIn(estimate.glucoseMmol, ceiling)
        val width = max(0f, widenedHigh - widenedLow)
        val confidence = (1f / (1f + width / CONFIDENCE_SCALE_MMOL)).coerceIn(0f, 1f)
        return estimate.copy(
            lower90Mmol = min(widenedLow, estimate.glucoseMmol),
            upper90Mmol = max(widenedHigh, estimate.glucoseMmol),
            confidence = confidence,
        )
    }

    fun snapshot(): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { output ->
            output.writeInt(SNAPSHOT_MAGIC)
            output.writeInt(SNAPSHOT_VERSION)
            output.writeBoolean(configuredCalibrationEnabled)
            output.writeBoolean(hasReferenceAnchor)
            output.writeFloat(lastFrontEndSigmaMmol)
            frontEnd.writeTo(output)
            val estimatorState = estimator.snapshot()
            output.writeInt(estimatorState.size)
            output.write(estimatorState)
        }
        bytes.toByteArray()
    }

    fun restore(snapshot: ByteArray?): Boolean {
        val restored = runCatching {
            if (snapshot == null || snapshot.isEmpty()) return@runCatching false
            DataInputStream(ByteArrayInputStream(snapshot)).use { input ->
                if (input.readInt() != SNAPSHOT_MAGIC) return@use false
                if (input.readInt() != SNAPSHOT_VERSION) return@use false
                val savedCalibrationEnabled = input.readBoolean()
                if (savedCalibrationEnabled != configuredCalibrationEnabled) return@use false
                val savedAnchored = input.readBoolean()
                val savedSigma = input.readFloat()
                if (!savedSigma.isFinite() || savedSigma <= 0f) return@use false
                if (!frontEnd.readFrom(input)) return@use false
                val estimatorSize = input.readInt()
                if (estimatorSize !in 1..MAX_ESTIMATOR_SNAPSHOT_BYTES) return@use false
                val estimatorBytes = ByteArray(estimatorSize)
                input.readFully(estimatorBytes)
                if (input.available() != 0) return@use false
                if (!estimator.restore(estimatorBytes)) return@use false
                hasReferenceAnchor = savedAnchored
                lastFrontEndSigmaMmol = savedSigma
                latestAdjustedEstimate = estimator.latestEstimate()?.let { inflateEstimate(it, savedSigma) }
                true
            }
        }.getOrDefault(false)
        if (!restored) reset()
        return restored
    }

    private companion object {
        private const val SNAPSHOT_MAGIC = 0x5349_4235
        private const val SNAPSHOT_VERSION = 4
        private const val MAX_ESTIMATOR_SNAPSHOT_BYTES = 16 * 1024
        private const val WARNING_FLAG_MASK = 0x0F
        private const val Z_90 = 1.6448536f
        private const val SQRT_2 = 1.4142135623730951
        private const val MIN_SIGMA_MMOL = 0.05f
        private const val CONFIDENCE_SCALE_MMOL = 3.0f
        private const val UNCALIBRATED_FRONT_END_SIGMA_MMOL = 0.49f
        private const val ANCHORED_FRONT_END_SIGMA_MMOL = 0.28f
        private const val DEPRESSION_SIGMA_PER_MMOL = 0.48f
        private const val WET_IN_EXTRA_SIGMA_MMOL = 0.45f
        private const val WARNING_EXTRA_SIGMA_MMOL = 0.25f

        /** Abramowitz & Stegun 7.1.26 erf approximation (max error < 1.5e-7). */
        private fun erfApprox(x: Double): Double {
            val sign = if (x < 0.0) -1.0 else 1.0
            val ax = abs(x)
            val t = 1.0 / (1.0 + 0.3275911 * ax)
            val poly = (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t
            return sign * (1.0 - poly * exp(-ax * ax))
        }
    }
}
