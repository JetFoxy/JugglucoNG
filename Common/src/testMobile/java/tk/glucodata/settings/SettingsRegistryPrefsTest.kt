package tk.glucodata.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * The typed reads of a [SettingDefinition] (plan §2.4): a value an old install stored as another
 * type falls back to the default instead of throwing at the call site, and a declared range is
 * applied the way the previous readers did with `coerceIn`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
// Keep Conscrypt from becoming the JVM-wide top JCA provider; see HistoryMigrationTest.
@ConscryptMode(ConscryptMode.Mode.OFF)
class SettingsRegistryPrefsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun aStoredValueIsRead() {
        SettingsRegistry.PREDICTION_HORIZON.prefs(context)!!.edit()
            .putInt(KEY_PREDICTION_HORIZON, 240).commit()

        assertEquals(240, SettingsRegistry.PREDICTION_HORIZON.readInt(context))
    }

    @Test
    fun aValueStoredAsAnotherTypeFallsBackToTheDefault() {
        SettingsRegistry.PREDICTION_CARB_ABSORPTION.prefs(context)!!.edit()
            .putString(KEY_PREDICTION_CARB_ABSORPTION, "not a number").commit()

        assertEquals(
            DEFAULT_PREDICTION_CARB_ABSORPTION_G_PER_H,
            SettingsRegistry.PREDICTION_CARB_ABSORPTION.readFloat(context),
            0.0f,
        )
    }

    @Test
    fun theDeclaredRangeIsApplied() {
        SettingsRegistry.PREDICTION_HORIZON.prefs(context)!!.edit()
            .putInt(KEY_PREDICTION_HORIZON, 10_000).commit()

        assertEquals(360, SettingsRegistry.PREDICTION_HORIZON.readIntClamped(context))
    }

    @Test fun firstEnableKeepsMovingAverageDefaultAndPreservesChosenMethod() {
        val smoothing = tk.glucodata.DataSmoothing
        assertEquals(false, smoothing.isEnabled(context))
        smoothing.setEnabled(context, true)
        assertEquals(false, smoothing.useCausalFilter(context))
        smoothing.setUseCausalFilter(context, true)
        smoothing.setMinutes(context, 7)
        smoothing.setEnabled(context, false)
        smoothing.setEnabled(context, true)
        assertEquals(true, smoothing.useCausalFilter(context))
        assertEquals(7, smoothing.getMinutes(context))
    }

    @Test fun legacyWindowWithoutAMethodKeepsMovingAverageAcrossDisableAndEnable() {
        SettingsRegistry.SMOOTHING_MINUTES.prefs(context)!!.edit().putInt(KEY_SMOOTHING_MINUTES, 3).commit()
        val smoothing = tk.glucodata.DataSmoothing
        smoothing.setEnabled(context, false)
        smoothing.setEnabled(context, true)
        assertEquals(false, smoothing.useCausalFilter(context))
        assertEquals(3, smoothing.getMinutes(context))
    }

    @Test fun anExplicitMovingAverageChoiceWinsEvenWithoutAWindow() {
        val smoothing = tk.glucodata.DataSmoothing
        smoothing.setUseCausalFilter(context, false)
        smoothing.setEnabled(context, true)
        assertEquals(false, smoothing.useCausalFilter(context))
    }

    @Test fun oldIntervalSurvivesFirstWindowEditAndNewIntervalSurvivesMasterAndMethodChanges() {
        val prefs = SettingsRegistry.SMOOTHING_MINUTES.prefs(context)!!
        prefs.edit().putInt(KEY_SMOOTHING_MINUTES, 3).putInt(KEY_SMOOTHING_TARGETS, 63).commit()
        val smoothing = tk.glucodata.DataSmoothing
        assertEquals(3, smoothing.exchangeThrottleIntervalMinutes(context))
        smoothing.setMinutes(context, 13)
        assertEquals(3, smoothing.graphCollapseMinutes(context))
        smoothing.setTargets(context, smoothing.targets(context).copy(intervalMinutes = 2))
        smoothing.setUseCausalFilter(context, true)
        smoothing.setEnabled(context, false)
        assertEquals(0, smoothing.exchangeThrottleIntervalMinutes(context))
        smoothing.setEnabled(context, true)
        assertEquals(2, smoothing.localCollapseMinutes(context))
        assertEquals(13, smoothing.getMinutes(context))
        org.junit.Assert.assertTrue(smoothing.useCausalFilter(context))
    }
}
