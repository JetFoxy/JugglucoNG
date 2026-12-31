# Sibionics Adaptive V3 — Vendor-Free Physical Front End + IMM EKF

**Status:** Experimental, opt-in (`SibionicsAlgorithmSelection.ADAPTIVE_V3` / `ADAPTIVE_V3_CALIBRATED`, storage IDs `10` / `11`). Defaults are unchanged (`STOCK_CALIBRATED`).

Adaptive V3 replaces the vendor algorithm dependency in Adaptive V2 (`SibionicsExactV115GCore` / `SibionicsExactV115GClip` / `SibionicsExactV116ACore`) with a small, first-principles physical front end ([SibionicsOpenFrontEnd.kt](../Common/src/main/java/tk/glucodata/drivers/sibionics/adaptive3/SibionicsOpenFrontEnd.kt)) wired directly into Glucy's existing open-source 4-mode IMM EKF ([AdaptiveV2Estimator.kt](../Common/src/main/java/tk/glucodata/drivers/sibionics/adaptive2/AdaptiveV2Estimator.kt)).

No vendor algorithm core is imported, instantiated, or advanced in either live processing or journal rebuilds.

## Motivation

Adaptive V2's probabilistic IMM EKF is already original open code, but it previously tapped `SibionicsSensorObservation` out of the vendor `v1.1.5G` / `v1.1.6A` cores at the ESA stage because feeding uncompensated raw packets directly produced ~20–27% MARD and hours of false hypoglycaemia.

Separately, full 1:1 black-box reconstruction of Sibionics's vendor libraries (as done for CareSens Air) is poor ROI: unlike CareSens Air's ~3.3k-LOC classical DSP pipeline with an exposed debug struct, Sibionics's `Clipping_filter` / `adjustment_range` / `Calibration_baseline` spans ~4,072 nested heuristic branches across two SDK families (`v1.1.5G` and `v1.1.6A`) over an opaque 2,476-byte context struct.

## Empirical findings across full wears

Analyzing two independent full GS1 wears (11-day `sibionics_exact_v115g_replay.csv` and a 14.2-day fresh GS1 wear `SIBI:U99T345GHS4`) plus a 3.2-day `v1.1.6A` trace (`sibionics_v116a_real_events.csv`) separated the vendor gap into two distinct effects:

1. **Constant slope + saturating additive baseline offset (~75% of the Days 1–14 gap):**
   - Daily regression of `stock` on `raw` shows a nearly constant electrode slope across wear life (`~1/1.40` on both GS1 sensors, daily `R² = 0.96–0.986`, `MAE = 0.11–0.21 mmol/L`). Modeling wear drift as a *multiplicative* sensitivity decay causes late-wear meal spikes to overshoot badly (`p95 > 4 mmol/L`).
   - Instead, the multi-day drift is predominantly a **saturating additive zero-current baseline offset** rising from `~0 mmol/L` on Day 1 to `+2.1–2.4 mmol/L` by Days 8–14 on both independent sensors.
2. **Nonlinear low-signal / Day-0 wet-in lifting (~25% of the gap):**
   - On the fresh 14-day GS1 wear, raw signal collapsed to `0.78–1.55 mmol/L` for 16 hours on Day 0 (hours 4–20) while vendor stock added `+3.2 to +4.1 mmol/L`.
   - On the `v1.1.6A` trace, `activeSensitivity` changed only 5 times in 3.2 days (3 early tweaks by minute 70, then `+0.0229` once every 24 hours), while ESA jumped up to `+3.02 mmol/L` whenever chemical current dipped into the `1.8–2.6 mmol/L` band.

## Physical model (`SibionicsOpenFrontEnd`)

Given `(rawMmol, temperatureC, index, factorySensitivity, usesV116AScale)`:

1. **Temperature compensation:** Linear Arrhenius-style correction around nominal skin temperature:
   ```text
   tCorr = clamp(1 + 0.03 * (34.5 - temperatureC), 0.80, 1.25)
   ```
   Defaults to `1.0` when temperature is non-finite.
2. **Electrode scale & QR factory sensitivity:**
   - **A/P/numeric 4-char QR codes** (GS1 CN/EU, Hematonix, GS3) continue to be decoded by `SibionicsSensitivity.tryDecode` in `SibionicsProtocol.kt`.
   - **`v1.1.6A`-family sensors** (EU, Hematonix, Sibionics 2) use the decoded QR/manual `factorySensitivity` directly (`raw * tCorr / factorySensitivity`).
   - **`v1.1.5G`-family sensors** (GS1 CN, GS3, GS1 Pro CN, GS3 CN) use nominal `1.40` by default because both full GS1 wears (with distinct QR codes `1.40` and `1.11`) exhibited the same `~1/1.40` stock slope — consistent with vendor `v1.1.5G` seeding its clipping context at a fixed `1.5` regardless of short-code sensitivity. Factory sensitivity is still preserved in metadata, and any per-sensor residual is absorbed when user calibration anchors are supplied.
3. **Saturating additive baseline offset:**
   ```text
   b(day) = 2.45 - (2.45 - b0) * exp(-day / 5.5)
   ```
   with `b0 = -0.25 mmol/L` for `v1.1.5G`-family sensors and `b0 = +0.55 mmol/L` for `v1.1.6A`-family sensors.
4. **Smooth online zero-current depression state (`b_dep(t)`):**
   - Handles severe Day-0 membrane wet-in / zero-current collapse without reproducing vendor stair-steps, stuck multi-hour overshoots, or hardcoded 24-hour cliff-drops, while keeping genuine clinical hypoglycaemia unmasked:
     - **Age-dependent collapse gate:** `engageThreshold(day) = 1.95 + 0.70 * exp(-day / 0.85)`. Any uncompensated reading above `2.65 mmol/L` on Day 0 or `1.95 mmol/L` on settled days receives **zero** depression lift, so Level-1 (`< 3.9`) and Level-2 (`< 3.0`) hypoglycaemia on settled sensors (and `>= 2.7 mmol/L` on Day 0) are never masked.
     - **Cubic Hermite ramp & multi-hour hold:** Below the gate, severity ramps smoothly (`depth^2 * (3 - 2 * depth)` over `1.2 mmol/L`) toward an active basal floor (`~4.05` during wet-in / active deep depression, `~2.60` settled, capped at `+3.40 mmol/L`). While the electrode remains pinned near zero current, `b_dep` holds steady (`tau_hold = 480 min`) instead of sinking prematurely with wall-clock time.
     - **Hypo-safe release:** Once `u_base` rises back above the gate, residual `b_dep` is immediately capped so `u_base + b_dep` cannot exceed the Level-1 hypo boundary (`3.85 mmol/L`), and the remainder fades rapidly (`12 → 5 min`), preventing leftover collapse lift from hiding a genuine low or causing rebound overshoots.
   - `b_dep` is persisted in `SibionicsOpenFrontEnd` snapshots (snapshot v2 / V3 wrapper v4) for deterministic restart continuation.
5. **Honest quality flags and depression-scaled uncertainty:**
   - `SibionicsOpenFrontEnd` raises open quality flags:
     - `FLAG_WARMUP` (`0x01`): `index < 60`
     - `FLAG_LOW_SIGNAL` (`0x02`): `chemicalMmol < 1.0`
     - `FLAG_TEMP_OUT_OF_RANGE` (`0x04`): `temperatureC` outside `10–42 °C`
     - `FLAG_RAW_SPIKE` (`0x08`): single-minute raw jump `> max(2.5, 0.35 * prevRaw)`
     - `FLAG_WET_IN_COLLAPSE` (`0x10`, severe): (`day < 1.0` and `chemicalMmol < 1.8`) or `b_dep >= 0.40 mmol/L`
   - Severe flags pause online baseline-noise adaptation and shift prior mass into the IMM EKF's `ARTIFACT` mode.
   - `SibionicsAdaptiveV3Context` adds front-end uncertainty in quadrature: a tighter calm base (`0.49 mmol/L` uncalibrated, `0.28 mmol/L` once anchored by user calibration) plus `0.48 * b_dep` (and `0.45 mmol/L` while `FLAG_WET_IN_COLLAPSE` is active), so calm settled periods stay compact while active wet-in recovery visibly widens the 90% credible band.

## Offline evaluation

Reference is vendor stock output (not capillary blood glucose; see [Limitations](#limitations)).

| Dataset | Bare Raw MARD | Adaptive V3 (0 BG) | 90% Interval Coverage | Notes |
| --- | ---: | ---: | ---: | --- |
| 11-day GS1 (`sibionics_exact_v115g_replay.csv`, `n = 3,146` post-warmup 5-min points, Kotlin `SibionicsAdaptiveV3Test`) | 27.04% | **12.27%** (MAE 0.54, bias +0.32) | **81.4%** | Constant-slope + additive-drift prior through IMM EKF, zero vendor code (`b_dep` inactive on healthy wear) |
| 3.2-day `v1.1.6A` (`sibionics_v116a_real_events.csv`, `n = 4,526`, `S0 = 1.197`, Kotlin `SibionicsAdaptiveV3Test`) | 16.95% | **12.12%** (MAE 0.54) | **80.2%** | Uses QR factory sensitivity directly, zero vendor code |
| 14.2-day fresh GS1 (`SIBI:U99T345GHS4`, full wear incl. 16h Day-0 wet-in, offline front-end replay) | 28.44% | **8.80%** (MAE 0.44, bias −0.13) | — | Days 1–14: 8.01% MARD; Day-0 wet-in recovers smoothly to ~3.6–4.0 mmol/L with wide band and caps/fades cleanly on release without hiding lows |

## Limitations and open validation

- **No capillary BG (fingerstick) clinical ground truth:** Offline benchmarks compare against Sibionics's stock algorithm output. Hardware validation across multiple users, sensor lots, and capillary/parallel-CGM references is required before considering V3 as a default or clinically equivalent replacement.
- **GS1 QR sensitivity vs nominal `1.40`:** Because vendor `v1.1.5G` ignores QR sensitivity internally, stock-referenced evaluation cannot tell whether GS1's true electrode slope against blood glucose follows QR `S0` or nominal `1.40`. Parallel capillary / reference-CGM wears across distinct GS1 QR lots are needed to settle this.
- **Day-0 wet-in & compression lows:** While `b_dep` recovers multi-hour Day-0 zero-current collapses smoothly and guards genuine clinical hypoglycaemia (`>= 2.7 mmol/L` on Day 0, `>= 2.0 mmol/L` settled), an extreme real hypoglycaemia below `1.95 mmol/L` on a fresh Day-0 sensor could overlap with wet-in collapse; the widened 90% credible band signals low certainty whenever `b_dep` is active, and a fingerstick should always be used to confirm unexpected low readings on Day 0.
- **Sibionics 2 14-char AI(21) probe codes:** V3 itself contains zero vendor code, while Sibionics 2 QR sensitivity decoding (`SibionicsProbeSensitivity.kt`) remains a separate pairing-time barcode parser (or printed P-format serial via `SibionicsSensitivity.tryDecode`).
