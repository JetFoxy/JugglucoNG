package tk.glucodata.drivers.sibionics

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.drivers.sibionics.adaptive3.SibionicsAdaptiveV3Context
import tk.glucodata.drivers.sibionics.adaptive3.SibionicsOpenFrontEnd

class SibionicsAdaptiveV3Test {

    private fun context(
        selection: SibionicsAlgorithmSelection = SibionicsAlgorithmSelection.ADAPTIVE_V3,
        variant: SibionicsConstants.Variant = SibionicsConstants.Variant.CHINESE,
        sensitivity: Float = 1.4f,
    ): SibionicsAlgorithmContext =
        SibionicsAlgorithmContext("v3-${selection.storageId}").apply {
            configure("46HU804EBJ4", sensitivity, variant, selection)
        }

    @Test
    fun storageIdsFitInsideExistingModelMaskWithoutChangingDefaults() {
        assertEquals(SibionicsAlgorithmSelection.ADAPTIVE_V3, SibionicsAlgorithmSelection.fromStorage(10))
        assertEquals(SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED, SibionicsAlgorithmSelection.fromStorage(11))
        assertEquals(SibionicsCustomAlgorithmModel.ADAPTIVE_V3, SibionicsAlgorithmSelection.ADAPTIVE_V3.model)
        assertEquals(SibionicsCustomAlgorithmModel.ADAPTIVE_V3, SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED.model)
        assertFalse(SibionicsAlgorithmSelection.ADAPTIVE_V3.calibrationEnabled)
        assertTrue(SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED.calibrationEnabled)
        assertTrue(SibionicsAlgorithmSelection.ADAPTIVE_V3.customModelEnabled)
        assertTrue(SibionicsCustomAlgorithmModel.ADAPTIVE_V3.providesUncertainty)
        assertTrue(SibionicsCustomAlgorithmModel.ADAPTIVE_V3.usesDirectReferences)
        assertTrue(SibionicsCustomAlgorithmModel.ADAPTIVE_V3.isVendorFree)
        assertFalse(SibionicsCustomAlgorithmModel.ADAPTIVE_V2.isVendorFree)
        assertEquals(
            SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED,
            SibionicsAlgorithmSelection.ADAPTIVE_V3.withCalibration(true),
        )
        assertEquals(
            SibionicsAlgorithmSelection.ADAPTIVE_V3,
            SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED.withCalibration(false),
        )
        assertEquals(
            SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED,
            SibionicsAlgorithmSelection.STOCK_CALIBRATED.withModel(SibionicsCustomAlgorithmModel.ADAPTIVE_V3),
        )
        assertEquals(SibionicsAlgorithmSelection.STOCK_CALIBRATED, SibionicsAlgorithmSelection.DEFAULT)
    }

    @Test
    fun adaptiveV3NeverAdvancesVendorCoresInLiveOrRebuildPaths() {
        val ctx = context(SibionicsAlgorithmSelection.ADAPTIVE_V3)
        repeat(200) { offset ->
            val index = offset + 1
            val out = ctx.process(
                rawMmol = 5.5f,
                temperatureC = 34.5f,
                index = index,
                mode = SibionicsAlgorithmMode.LIVE,
                impedance = 2_900f,
                eventTimeMs = index * 60_000L,
            )
            assertTrue("index=$index out=$out", out.isFinite() && out > 0f)
        }
        assertNull("vendor chemical signal must remain untouched", ctx.latestChemicalSignal())
        assertNull("vendor sensor observation must remain untouched", ctx.latestSensorObservation())
        assertNotNull(ctx.latestProbabilisticEstimate())
        assertNotNull(ctx.latestUncertaintyMmol())

        val samples = (1..200).map { idx ->
            SibionicsSourceSample(
                index = idx,
                timestampMs = idx * 60_000L,
                rawMmol = 5.5f,
                temperatureC = 34.5f,
                impedance = 2_900f,
                variantId = 0,
            )
        }
        val rebuilt = SibionicsAlgorithmRebuilder.rebuild(
            sensorId = "v3-rebuild",
            sourceSamples = samples,
            selection = SibionicsAlgorithmSelection.ADAPTIVE_V3,
            variant = SibionicsConstants.Variant.CHINESE,
            shortCode = "46HU804EBJ4",
            sensitivity = 1.4f,
            unitIsMmol = true,
        ) { _, _ -> error("vendor display calibration callback must not run for Adaptive V3") }

        assertEquals(200, rebuilt.readings.size)
        assertNull(rebuilt.context.latestChemicalSignal())
        assertNull(rebuilt.context.latestSensorObservation())
        assertTrue(rebuilt.readings.all { it.uncertainty?.isUsable == true })
    }

    @Test
    fun openFrontEndRejectsInvalidRawAndHonoursVariantScaleAndAdditiveDrift() {
        val gs1 = SibionicsOpenFrontEnd(factorySensitivity = 1.11f, usesV116AScale = false)
        assertNull(gs1.process(0f, 34.5f, 1))
        assertNull(gs1.process(Float.NaN, 34.5f, 1))
        assertNull(gs1.process(-1f, 34.5f, 1))
        assertNull(gs1.process(5f, 34.5f, 0))

        val day1 = gs1.process(5.6f, 34.5f, 1_440)!!
        val day10 = gs1.process(5.6f, 34.5f, 14_400)!!
        assertEquals(SibionicsOpenFrontEnd.FAMILY_OPEN_V3, day1.family)
        assertEquals(SibionicsOpenFrontEnd.GS1_NOMINAL_SCALE, day1.activeSensitivity, 1e-5f)
        assertEquals(1.11f, day1.factorySensitivity, 1e-5f)
        // Additive baseline offset rises smoothly across wear life while slope stays constant.
        assertTrue(
            "day1=${day1.sensorStateCompensationMmol} day10=${day10.sensorStateCompensationMmol}",
            day10.sensorStateCompensationMmol > day1.sensorStateCompensationMmol + 1.4f,
        )
        assertEquals(day1.chemicalMmol, day10.chemicalMmol, 1e-5f)

        val v116 = SibionicsOpenFrontEnd(factorySensitivity = 1.75f, usesV116AScale = true)
        val v116Obs = v116.process(7.0f, 34.5f, 1_440)!!
        assertEquals(1.75f, v116Obs.activeSensitivity, 1e-5f)
        assertEquals(4.0f, v116Obs.chemicalMmol, 1e-4f)
    }

    @Test
    fun dayZeroWetInCollapseRecoversSmoothlyWidensBandAndReleasesWithoutOvershoot() {
        val v3 = SibionicsAdaptiveV3Context().apply { configure(1.11f, usesV116AScale = false) }
        var normalWidth = 0f
        var wetInGlucose = 0f
        var wetInWidth = 0f
        var peakReboundGlucose = 0f
        var settledGlucose = 0f
        var settledWidth = 0f
        for (i in 1..480) {
            val raw = when {
                i <= 120 -> 6.5f
                i <= 360 -> 0.8f
                else -> 6.5f
            }
            val est = v3.process(
                rawMmol = raw,
                temperatureC = 34.5f,
                impedance = 2_900f,
                index = i,
                eventTimeMs = i * 60_000L,
            )!!
            val width = est.upper90Mmol - est.lower90Mmol
            if (i == 120) normalWidth = width
            if (i == 300) {
                wetInGlucose = est.glucoseMmol
                wetInWidth = width
                val flags = v3.latestObservation()!!.qualityFlags
                assertTrue(
                    "expected FLAG_WET_IN_COLLAPSE in 0x${flags.toString(16)}",
                    flags and SibionicsOpenFrontEnd.FLAG_WET_IN_COLLAPSE != 0,
                )
            }
            if (i in 361..420 && est.glucoseMmol > peakReboundGlucose) {
                peakReboundGlucose = est.glucoseMmol
            }
            if (i == 480) {
                settledGlucose = est.glucoseMmol
                settledWidth = width
            }
        }
        assertTrue(
            "wet-in recovery should lift flatlined 0.8 raw into 3.0..4.3 mmol/L, got $wetInGlucose",
            wetInGlucose in 3.0f..4.3f,
        )
        assertTrue(
            "wetInWidth=$wetInWidth should be much wider than normalWidth=$normalWidth",
            wetInWidth > normalWidth * 1.8f,
        )
        assertTrue(
            "rebound peak ($peakReboundGlucose) must release smoothly without severe overshoot (< 7.2 mmol/L)",
            peakReboundGlucose < 7.2f,
        )
        assertTrue(
            "post-recovery glucose ($settledGlucose) should return to normal ~4.0..5.2 mmol/L",
            settledGlucose in 4.0f..5.2f,
        )
        assertTrue(
            "settledWidth=$settledWidth should tighten back down after rebound vs wetInWidth=$wetInWidth",
            settledWidth < wetInWidth * 0.6f,
        )
    }

    @Test
    fun realHypoglycaemiaIsNeverMaskedByDepressionRecovery() {
        fun verifyHypo(day: Double, targetMmol: Float, holdMinutes: Int, maxAllowedError: Float) {
            val frontEnd = SibionicsOpenFrontEnd(factorySensitivity = 1.11f, usesV116AScale = false)
            val v3 = SibionicsAdaptiveV3Context().apply { configure(1.11f, usesV116AScale = false) }
            val startIdx = (day * 1440.0).toInt()
            val ageOffset = 2.45 - (2.45 - (-0.25)) * kotlin.math.exp(-day / 5.5)
            var maxDepression = 0f
            var maxHoldEstimate = 0f
            for (k in 0 until 120 + holdMinutes) {
                val idx = startIdx + k
                val trueGlucose = when {
                    k < 60 -> 5.5
                    k < 75 -> 5.5 - (5.5 - targetMmol) * ((k - 60) / 15.0)
                    k < 75 + holdMinutes -> targetMmol.toDouble()
                    else -> 5.5
                }
                val raw = ((trueGlucose - ageOffset) * 1.40).coerceAtLeast(0.3).toFloat()
                frontEnd.process(raw, 34.5f, idx)
                val est = v3.process(raw, 34.5f, 2_900f, idx, idx * 60_000L)!!
                if (k in (80 until 75 + holdMinutes)) {
                    if (frontEnd.latestDepressionOffsetMmol > maxDepression) {
                        maxDepression = frontEnd.latestDepressionOffsetMmol
                    }
                    if (est.glucoseMmol > maxHoldEstimate) {
                        maxHoldEstimate = est.glucoseMmol
                    }
                }
            }
            assertTrue(
                "day=$day hypo=$targetMmol should not engage depression lift (maxDepression=$maxDepression)",
                maxDepression < 0.05f,
            )
            assertTrue(
                "day=$day hypo=$targetMmol estimate ($maxHoldEstimate) drifted too high (limit ${targetMmol + maxAllowedError})",
                maxHoldEstimate <= targetMmol + maxAllowedError,
            )
        }

        // Day 0.25 genuine hypo >= 2.8 mmol/L and settled Day 4 hypos down to 2.2 mmol/L stay unmasked.
        verifyHypo(day = 0.25, targetMmol = 3.0f, holdMinutes = 45, maxAllowedError = 0.30f)
        verifyHypo(day = 4.0, targetMmol = 3.3f, holdMinutes = 60, maxAllowedError = 0.25f)
        verifyHypo(day = 4.0, targetMmol = 2.8f, holdMinutes = 45, maxAllowedError = 0.25f)
        verifyHypo(day = 4.0, targetMmol = 2.3f, holdMinutes = 30, maxAllowedError = 0.25f)
    }

    @Test
    fun collapseFollowedBySustainedLowDoesNotHideHypoglycaemiaDuringRelease() {
        val frontEnd = SibionicsOpenFrontEnd(factorySensitivity = 1.11f, usesV116AScale = false)
        val v3 = SibionicsAdaptiveV3Context().apply { configure(1.11f, usesV116AScale = false) }
        // Build up a large Day-0 depression offset during a 3-hour signal collapse.
        for (idx in 1..240) {
            val raw = if (idx <= 60) 6.5f else 0.8f
            frontEnd.process(raw, 34.5f, idx)
            v3.process(raw, 34.5f, 2_900f, idx, idx * 60_000L)
        }
        assertTrue(
            "expected large depressionOffsetMmol after Day-0 collapse, got ${frontEnd.latestDepressionOffsetMmol}",
            frontEnd.latestDepressionOffsetMmol > 2.5f,
        )

        // Immediately transition into a genuine sustained 3.0 mmol/L low (above engageThreshold).
        // Residual depression must never hide the low in the normal range or delay low warnings.
        var maxFrontEndDuringLow = 0f
        var maxV3AfterFiveMinutes = 0f
        var v3AtTwentyMinutes = Float.NaN
        for (offset in 1..45) {
            val idx = 240 + offset
            val day = idx / 1440.0
            val ageOffset = 2.45 - (2.45 - (-0.25)) * kotlin.math.exp(-day / 5.5)
            val rawForLow = ((3.0 - ageOffset) * 1.40).coerceAtLeast(0.3).toFloat()
            val obs = frontEnd.process(rawForLow, 34.5f, idx)!!
            val est = v3.process(rawForLow, 34.5f, 2_900f, idx, idx * 60_000L)!!
            if (obs.calibratedMmol > maxFrontEndDuringLow) maxFrontEndDuringLow = obs.calibratedMmol
            if (offset >= 5 && est.glucoseMmol > maxV3AfterFiveMinutes) maxV3AfterFiveMinutes = est.glucoseMmol
            if (offset == 20) v3AtTwentyMinutes = est.glucoseMmol
        }
        assertTrue(
            "front end must immediately cap release below Level-1 hypo boundary (< 3.9), got $maxFrontEndDuringLow",
            maxFrontEndDuringLow < 3.9f,
        )
        assertTrue(
            "V3 estimate 5+ min into sustained 3.0 low must stay in low range (< 3.9), got $maxV3AfterFiveMinutes",
            maxV3AfterFiveMinutes < 3.9f,
        )
        assertTrue(
            "V3 estimate 20 min into sustained 3.0 low should converge near 3.0 (<= 3.35), got $v3AtTwentyMinutes",
            v3AtTwentyMinutes <= 3.35f,
        )
    }

    @Test
    fun calmSettledSensorMaintainsTightCredibleRibbon() {
        val v3 = SibionicsAdaptiveV3Context().apply { configure(1.11f, usesV116AScale = false) }
        var lastWidth = Float.NaN
        for (k in 0 until 180) {
            val idx = 20_000 + k
            val est = v3.process(
                rawMmol = 3.4f,
                temperatureC = 34.5f,
                impedance = 2_900f,
                index = idx,
                eventTimeMs = idx * 60_000L,
            )!!
            lastWidth = est.upper90Mmol - est.lower90Mmol
        }
        assertTrue(
            "calm Day-14 sensor 90% credible band should stay tight (< 1.90 mmol/L), got $lastWidth",
            lastWidth in 0.8f..1.90f,
        )
    }

    @Test
    fun snapshotContinuesDeterministicallyThroughBothContextAndWrapper() {
        val original = context(SibionicsAlgorithmSelection.ADAPTIVE_V3)
        repeat(240) { offset ->
            val idx = offset + 1
            // Include a Day-0 wet-in dip so non-zero depressionOffsetMmol is captured in the snapshot.
            val raw = if (idx < 150) 5.5f + (idx % 7) * 0.1f else 0.9f
            original.process(
                rawMmol = raw,
                temperatureC = 34.3f,
                index = idx,
                mode = SibionicsAlgorithmMode.REPLAY,
                impedance = 2_900f,
                eventTimeMs = idx * 60_000L,
            )
        }
        val restored = context(SibionicsAlgorithmSelection.ADAPTIVE_V3)
        assertTrue(restored.restore(original.snapshot()))
        assertEquals(original.customContinuationIndex(), restored.customContinuationIndex())

        for (idx in 241..265) {
            val raw = if (idx < 250) 0.9f else 5.2f + (idx - 250) * 0.1f
            val expected = original.process(raw, 34.4f, idx, SibionicsAlgorithmMode.REPLAY, 2_900f, idx * 60_000L)
            val actual = restored.process(raw, 34.4f, idx, SibionicsAlgorithmMode.REPLAY, 2_900f, idx * 60_000L)
            assertEquals("idx=$idx", expected, actual, 0f)
            assertEquals(original.latestProbabilisticEstimate(), restored.latestProbabilisticEstimate())
        }
    }

    @Test
    fun calibrationAnchorsApplyOnlyWhenCalibrationEnabled() {
        val anchors = listOf(SibionicsCalibrationAnchor(sensorMmol = 5.0f, referenceMmol = 7.5f, timestampMs = 120 * 60_000L))
        fun run(selection: SibionicsAlgorithmSelection): Pair<Float, Float> {
            val ctx = context(selection)
            var last = Float.NaN
            var shift = 0f
            for (idx in 1..180) {
                last = ctx.process(
                    rawMmol = 6.0f,
                    temperatureC = 34.5f,
                    index = idx,
                    mode = SibionicsAlgorithmMode.REPLAY,
                    impedance = 2_900f,
                    eventTimeMs = idx * 60_000L,
                    calibrationAnchors = anchors,
                )
                val currentShift = ctx.latestReferenceShiftMmol()
                if (abs(currentShift) > abs(shift)) shift = currentShift
            }
            return last to shift
        }
        val (uncal, uncalShift) = run(SibionicsAlgorithmSelection.ADAPTIVE_V3)
        val (cal, calShift) = run(SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED)
        assertEquals(0f, uncalShift, 1e-6f)
        assertTrue("calShift=$calShift", calShift > 0.2f)
        assertTrue("cal=$cal should exceed uncal=$uncal", cal > uncal + 0.5f)
    }

    @Test
    fun realElevenDayGs1ReplayBeatsRawByWideMarginWithoutVendorCode() {
        val lines = checkNotNull(javaClass.classLoader?.getResourceAsStream("sibionics_exact_v115g_replay.csv"))
            .bufferedReader().readLines().drop(1)
        val v3 = SibionicsAdaptiveV3Context().apply { configure(1.40f, usesV116AScale = false) }
        var n = 0
        var sumRelRaw = 0.0
        var sumRelV3 = 0.0
        var sumAbsV3 = 0.0
        var sumBiasV3 = 0.0
        var covered = 0
        lines.forEach { line ->
            val f = line.split(',')
            if (f.size < 4) return@forEach
            val idx = f[0].toInt()
            val raw = f[1].toFloat()
            val temp = f[2].toFloat()
            val vendor = f[3].toFloatOrNull() ?: 0f
            val est = v3.process(
                rawMmol = raw,
                temperatureC = temp,
                impedance = 2_900f,
                index = idx,
                eventTimeMs = idx * 60_000L,
            )
            if (idx >= 60 && vendor > 0f && est != null && est.isUsable) {
                sumRelRaw += abs(raw - vendor) / vendor
                sumRelV3 += abs(est.glucoseMmol - vendor) / vendor
                sumAbsV3 += abs(est.glucoseMmol - vendor)
                sumBiasV3 += (est.glucoseMmol - vendor)
                if (vendor in est.lower90Mmol..est.upper90Mmol) covered++
                n++
            }
        }
        val rawMard = sumRelRaw / n * 100.0
        val v3Mard = sumRelV3 / n * 100.0
        val v3Mae = sumAbsV3 / n
        val v3Bias = sumBiasV3 / n
        val cov90 = covered.toDouble() / n * 100.0
        println(
            "V3_11D_GS1 n=%d rawMard=%.2f%% v3Mard=%.2f%% mae=%.3f bias=%+.3f cov90=%.1f%%"
                .format(n, rawMard, v3Mard, v3Mae, v3Bias, cov90),
        )
        assertTrue("expected >3000 post-warmup 5-min points, got $n", n > 3_000)
        assertTrue("V3 MARD ($v3Mard%) should beat raw ($rawMard%) substantially", v3Mard < 13.0)
        assertTrue("V3 MAE ($v3Mae) should be < 0.65 mmol/L", v3Mae < 0.65)
        assertTrue("V3 abs bias ($v3Bias) should be < 0.45 mmol/L", abs(v3Bias) < 0.45)
        assertTrue("V3 90% coverage ($cov90%) should be well calibrated (>= 80%)", cov90 >= 80.0)
    }

    @Test
    fun realV116ATraceUsesFactorySensitivityWithoutVendorCode() {
        val lines = checkNotNull(javaClass.classLoader?.getResourceAsStream("sibionics_v116a_real_events.csv"))
            .bufferedReader().readLines().drop(1)
        val v3 = SibionicsAdaptiveV3Context().apply { configure(1.197f, usesV116AScale = true) }
        var n = 0
        var sumRelRaw = 0.0
        var sumRelV3 = 0.0
        var sumAbsV3 = 0.0
        var covered = 0
        lines.forEach { line ->
            val f = line.split(',')
            if (f.size < 9) return@forEach
            val idx = f[0].toInt()
            val ts = f[1].toLong()
            val activeSens = f[4].toFloat()
            val stock = f[7].toFloat()
            val chemical = f[8].toFloat()
            val rawComp = chemical * activeSens
            val est = v3.process(
                rawMmol = rawComp,
                temperatureC = 34.5f,
                impedance = 2_900f,
                index = idx,
                eventTimeMs = ts,
            )
            if (idx >= 60 && stock > 0f && est != null && est.isUsable) {
                sumRelRaw += abs(rawComp - stock) / stock
                sumRelV3 += abs(est.glucoseMmol - stock) / stock
                sumAbsV3 += abs(est.glucoseMmol - stock)
                if (stock in est.lower90Mmol..est.upper90Mmol) covered++
                n++
            }
        }
        val rawMard = sumRelRaw / n * 100.0
        val v3Mard = sumRelV3 / n * 100.0
        val v3Mae = sumAbsV3 / n
        val cov90 = covered.toDouble() / n * 100.0
        println(
            "V3_V116A n=%d rawMard=%.2f%% v3Mard=%.2f%% mae=%.3f cov90=%.1f%%"
                .format(n, rawMard, v3Mard, v3Mae, cov90),
        )
        assertTrue("expected >4000 points, got $n", n > 4_000)
        assertTrue("V3 MARD ($v3Mard%) should beat raw ($rawMard%)", v3Mard < rawMard)
        assertTrue("V3 MARD ($v3Mard%) should be < 15%", v3Mard < 15.0)
        assertTrue("V3 90% coverage ($cov90%) should be well calibrated (>= 75%)", cov90 >= 75.0)
    }

    @Test
    fun wearCanonicalMgdlAnchorsConvertToMmolEvenWhenDisplayUnitIsMmol() {
        assertTrue(tk.glucodata.SyncedWearCalibrationProvider.activeCalibrationAnchorsAreMgdl())

        // On Wear OS with mmol/L selected, SyncedWearCalibrationProvider still returns mg/dL.
        val wearPacked = doubleArrayOf(90.0, 108.0, 120 * 60_000.0)
        val wearDecoded = SibionicsBleManager.decodeReferenceAnchors(
            packed = wearPacked,
            unitIsMmol = true,
            anchorsAreCanonicalMgdl = true,
        )
        assertEquals(1, wearDecoded.size)
        assertEquals(5.0f, wearDecoded[0].sensorMmol, 1e-4f)
        assertEquals(6.0f, wearDecoded[0].referenceMmol, 1e-4f)

        // Feed the decoded Wear anchor into calibrated V3 to verify it is accepted (inside 1..35 mmol/L).
        val ctx = context(SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED)
        var maxShift = 0f
        for (idx in 1..150) {
            ctx.process(
                rawMmol = 5.0f,
                temperatureC = 34.5f,
                index = idx,
                mode = SibionicsAlgorithmMode.LIVE,
                impedance = 2_900f,
                eventTimeMs = idx * 60_000L,
                calibrationAnchors = wearDecoded,
            )
            val s = ctx.latestReferenceShiftMmol()
            if (abs(s) > abs(maxShift)) maxShift = s
        }
        assertTrue("decoded Wear anchor must shift calibrated V3 (maxShift=$maxShift)", abs(maxShift) > 0.1f)

        // Phone provider returns display units: mmol/L stays unchanged, mg/dL converts by 1/18.
        val phoneMmol = SibionicsBleManager.decodeReferenceAnchors(
            packed = doubleArrayOf(5.0, 6.0, 60_000.0),
            unitIsMmol = true,
            anchorsAreCanonicalMgdl = false,
        )
        assertEquals(6.0f, phoneMmol[0].referenceMmol, 1e-4f)

        val phoneMgdl = SibionicsBleManager.decodeReferenceAnchors(
            packed = doubleArrayOf(90.0, 108.0, 60_000.0),
            unitIsMmol = false,
            anchorsAreCanonicalMgdl = false,
        )
        assertEquals(6.0f, phoneMgdl[0].referenceMmol, 1e-4f)
    }

    @Test
    fun switchingAcrossVendorFreeBoundaryOrCalibrationDefersLiveSwitchAndRejectsMismatchedSnapshots() {
        // Switching away from V3 mid-session must defer until rebuild advances the vendor core.
        assertTrue(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.ADAPTIVE_V3,
                requested = SibionicsAlgorithmSelection.STOCK,
                lastIndex = 200,
            ),
        )
        assertTrue(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED,
                requested = SibionicsAlgorithmSelection.ADAPTIVE_V2,
                lastIndex = 200,
            ),
        )
        // Switching INTO V3 or toggling V3 calibration mid-session must also defer so V3
        // never cold-starts mid-wear or persists a 1-sample un-warmed checkpoint.
        assertTrue(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.STOCK,
                requested = SibionicsAlgorithmSelection.ADAPTIVE_V3,
                lastIndex = 200,
            ),
        )
        assertTrue(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.ADAPTIVE_V2,
                requested = SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED,
                lastIndex = 200,
            ),
        )
        assertTrue(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.ADAPTIVE_V3,
                requested = SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED,
                lastIndex = 200,
            ),
        )
        assertTrue(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED,
                requested = SibionicsAlgorithmSelection.ADAPTIVE_V3,
                lastIndex = 200,
            ),
        )
        // Same selection, vendor-to-vendor, or fresh start (lastIndex <= 1) do not defer.
        assertFalse(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.ADAPTIVE_V3,
                requested = SibionicsAlgorithmSelection.ADAPTIVE_V3,
                lastIndex = 200,
            ),
        )
        assertFalse(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.STOCK,
                requested = SibionicsAlgorithmSelection.ADAPTIVE_V2,
                lastIndex = 200,
            ),
        )
        assertFalse(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.ADAPTIVE_V3,
                requested = SibionicsAlgorithmSelection.STOCK,
                lastIndex = 1,
            ),
        )
        assertFalse(
            SibionicsBleManager.shouldDeferLiveSelectionSwitch(
                previousApplied = SibionicsAlgorithmSelection.STOCK,
                requested = SibionicsAlgorithmSelection.ADAPTIVE_V3,
                lastIndex = 1,
            ),
        )

        // Snapshots must never cross the vendor-free boundary in either direction,
        // nor mix calibrated and uncalibrated V3 estimator states.
        val v3 = context(SibionicsAlgorithmSelection.ADAPTIVE_V3)
        val v3Cal = context(SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED)
        val stock = context(SibionicsAlgorithmSelection.STOCK)
        val v2 = context(SibionicsAlgorithmSelection.ADAPTIVE_V2)
        repeat(100) { offset ->
            val idx = offset + 1
            v3.process(6.0f, 34.5f, idx, SibionicsAlgorithmMode.LIVE, 2_900f, idx * 60_000L)
            v3Cal.process(6.0f, 34.5f, idx, SibionicsAlgorithmMode.LIVE, 2_900f, idx * 60_000L)
            stock.process(6.0f, 34.5f, idx, SibionicsAlgorithmMode.LIVE, 2_900f, idx * 60_000L)
            v2.process(6.0f, 34.5f, idx, SibionicsAlgorithmMode.LIVE, 2_900f, idx * 60_000L)
        }
        val v3Snapshot = v3.snapshot()
        val v3CalSnapshot = v3Cal.snapshot()
        val stockSnapshot = stock.snapshot()
        val v2Snapshot = v2.snapshot()

        // V3 -> vendor-backed rejected
        assertFalse(context(SibionicsAlgorithmSelection.STOCK).restore(v3Snapshot))
        assertFalse(context(SibionicsAlgorithmSelection.ADAPTIVE_V2).restore(v3Snapshot))
        // vendor-backed -> V3 rejected (forces startup/journal recovery instead of cold-starting V3)
        assertFalse(context(SibionicsAlgorithmSelection.ADAPTIVE_V3).restore(stockSnapshot))
        assertFalse(context(SibionicsAlgorithmSelection.ADAPTIVE_V3).restore(v2Snapshot))
        assertFalse(context(SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED).restore(stockSnapshot))
        // V3 <-> V3_CALIBRATED rejected so fingerstick-shifted EKF state cannot leak across calibration toggle
        assertFalse(context(SibionicsAlgorithmSelection.ADAPTIVE_V3).restore(v3CalSnapshot))
        assertFalse(context(SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED).restore(v3Snapshot))
        // Exact same selection restores cleanly
        assertTrue(context(SibionicsAlgorithmSelection.ADAPTIVE_V3).restore(v3Snapshot))
        assertTrue(context(SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED).restore(v3CalSnapshot))
    }

    @Test
    fun reconfiguringV3ContextOrAlgorithmSelectionClearsStaleEstimatorState() {
        val v3 = SibionicsAdaptiveV3Context().apply {
            configure(sensitivity = 1.11f, usesV116AScale = false, calibrationEnabled = true)
        }
        val anchor = tk.glucodata.drivers.sibionics.adaptive2.AdaptiveV2Reference(7.5f, 120 * 60_000L)
        for (idx in 1..150) {
            val raw = if (idx < 80) 5.5f else 0.9f
            v3.process(
                rawMmol = raw,
                temperatureC = 34.5f,
                impedance = 2_900f,
                index = idx,
                eventTimeMs = idx * 60_000L,
                references = listOf(anchor),
            )
        }
        assertNotNull(v3.latestEstimate())
        assertEquals(150, v3.continuationIndex())

        // Changing calibrationEnabled or sensitivity must reset front-end, EKF, and wrapper state.
        v3.configure(sensitivity = 1.11f, usesV116AScale = false, calibrationEnabled = false)
        assertNull(v3.latestEstimate())
        assertNull(v3.latestObservation())
        assertNull(v3.continuationIndex())

        // Reconfiguring SibionicsAlgorithmContext to a different selection must also clear stale custom state.
        val ctx = context(SibionicsAlgorithmSelection.ADAPTIVE_V3)
        repeat(60) { offset ->
            val idx = offset + 1
            ctx.process(6.0f, 34.5f, idx, SibionicsAlgorithmMode.LIVE, 2_900f, idx * 60_000L)
        }
        assertEquals(60, ctx.customContinuationIndex())
        assertNotNull(ctx.latestProbabilisticEstimate())

        ctx.configure("46HU804EBJ4", 1.4f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.ADAPTIVE_V2)
        assertNull("changing selection via configure must not keep stale continuation", ctx.customContinuationIndex())
        assertNull("changing selection via configure must clear stale probabilistic estimate", ctx.latestProbabilisticEstimate())
    }

    @Test
    fun integratesUserCalibrationFollowsRunningSelectionWhileDeferredSwitchWaitsForRebuild() {
        // Running calibrated V3 while requesting uncalibrated STOCK keeps V3 active until rebuild,
        // so integratesUserCalibration must keep reporting true until the rebuilt STOCK context takes over.
        val running = SibionicsAlgorithmSelection.ADAPTIVE_V3_CALIBRATED
        val requested = SibionicsAlgorithmSelection.STOCK
        assertTrue(SibionicsBleManager.shouldDeferLiveSelectionSwitch(running, requested, lastIndex = 200))
        assertTrue(SibionicsBleManager.integratesUserCalibrationFor(isRawMode = false, appliedSelection = running))
        assertFalse(SibionicsBleManager.integratesUserCalibrationFor(isRawMode = true, appliedSelection = running))
        assertFalse(SibionicsBleManager.integratesUserCalibrationFor(isRawMode = false, appliedSelection = requested))
    }
}
