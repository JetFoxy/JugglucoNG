package tk.glucodata.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tk.glucodata.Applic
import tk.glucodata.OutboundApiSettings
import tk.glucodata.ui.theme.AppTypography

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w480dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OutboundDestinationEditorTests {
    @get:Rule val compose = createComposeRule()

    @Test fun apiSourcePresetOpensThePickerAndUrlRemainsEditable() {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(), typography = AppTypography) {
                Box(Modifier.width(360.dp).height(720.dp).testTag("panel")) {
                    ApiSourceSettingsScreen(rememberNavController())
                }
            }
        }
        compose.onNodeWithText("Source URL").assert(hasSetTextAction())
        val preset = compose.onNodeWithText("Preset").assertHasClickAction().assert(!hasSetTextAction())
        capture("api-source")
        preset.performClick()
        compose.onNode(hasText("API source") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(isSelected() and hasText("Custom JSON endpoint")).assertIsDisplayed()
        capture("source-presets", dialog = true)
    }

    @Test fun telegramSeparatesChoicesFromEditableValues() {
        var destination by mutableStateOf(OutboundApiSettings.createDestination(OutboundApiSettings.PRESET_TELEGRAM_BOT))
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(), typography = AppTypography) {
                Surface(Modifier.width(417.dp).testTag("panel"), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        DestinationEditor(destination, false, {}, { destination = it }, {})
                    }
                }
            }
        }
        val type = compose.onNodeWithText("Destination type")
        val trigger = compose.onNodeWithText("When to send")
        for (choice in listOf(type, trigger)) {
            choice.assertIsDisplayed().assertHasClickAction().assert(!hasSetTextAction())
        }
        val name = compose.onNode(hasSetTextAction() and hasText("Telegram bot"))
        val interval = compose.onNode(hasSetTextAction() and hasText("Minimum interval (minutes)"))
        assertTrue(type.fetchSemanticsNode().boundsInRoot.bottom <= name.fetchSemanticsNode().boundsInRoot.top)
        assertTrue(trigger.fetchSemanticsNode().boundsInRoot.bottom <= interval.fetchSemanticsNode().boundsInRoot.top)
        val url = compose.onNode(hasSetTextAction() and hasText("POST URL"))
        assertTrue(url.fetchSemanticsNode().boundsInRoot.height > name.fetchSemanticsNode().boundsInRoot.height)
        capture("destination-telegram")
        val endpoint = destination.url
        url.performTextReplacement("https://example.org/\napi")
        compose.runOnIdle { assertEquals(endpoint, destination.url) }
        url.performTextReplacement("https://example.org/api")
        compose.runOnIdle { assertEquals("https://example.org/api", destination.url) }
        compose.runOnIdle {
            destination = destination.copy(triggerMode = OutboundApiSettings.TRIGGER_AT_OR_BELOW)
        }
        val unit = if (Applic.unit == 1) "mmol/L" else "mg/dL"
        trigger.assert(!hasText(unit, substring = true)).assert(hasContentDescription(unit, substring = true))
        trigger.performClick()
        compose.onAllNodes(isSelectable()).assertCountEquals(4)
    }

    @Test fun triggerChoicesAndMmolLimits() = checkTriggers(mmol = true)

    @Test fun triggerChoicesAndMgdlLimitsWithLargeText() = checkTriggers(mmol = false)

    private fun checkTriggers(mmol: Boolean) {
        val previous = Applic.unit
        try {
            Applic.unit = if (mmol) 1 else 2
            var destination by mutableStateOf(OutboundApiSettings.createDestination(OutboundApiSettings.PRESET_TELEGRAM_BOT))
            compose.setContent {
                MaterialTheme(colorScheme = if (mmol) darkColorScheme() else lightColorScheme(), typography = AppTypography) {
                    CompositionLocalProvider(LocalDensity provides Density(1f, if (mmol) 1f else 1.5f)) {
                        Surface(Modifier.width(if (mmol) 449.dp else 320.dp).testTag("panel")) {
                            TriggerEditorContent(destination) { destination = it }
                        }
                    }
                }
            }
            val choices = compose.onAllNodes(isSelectable()).assertCountEquals(4)
            choices[0].assertIsSelected()
            val unit = if (mmol) "mmol/L" else "mg/dL"
            for (suffix in listOf("mmol/L", "mg/dL")) {
                compose.onAllNodes(hasText(suffix, substring = true), useUnmergedTree = true).assertCountEquals(0)
            }
            choices[1].assert(hasContentDescription(unit, substring = true))
            choices[2].assert(hasContentDescription(unit, substring = true))
            choices[3].assert(hasContentDescription(unit, substring = true))
            val fields = compose.onAllNodes(hasSetTextAction()).assertCountEquals(2)
            fields[0].assert(hasContentDescription("Low, $unit"))
            fields[1].assert(hasContentDescription("High, $unit"))
            val low = fields[0].fetchSemanticsNode().boundsInRoot
            val high = fields[1].fetchSemanticsNode().boundsInRoot
            if (mmol) assertTrue(high.left >= low.right + 20) else assertTrue(high.top >= low.bottom + 20)
            capture(if (mmol) "trigger-mmol" else "trigger-mgdl-large")
            choices[1].performClick().assertIsSelected()
            compose.runOnIdle { assertEquals(OutboundApiSettings.TRIGGER_AT_OR_BELOW, destination.triggerMode) }
            choices[2].performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(250)
            if (mmol) capture("trigger-pressed")
            choices[2].performTouchInput { up() }
            choices[2].assertIsSelected()
            compose.runOnIdle { assertEquals(OutboundApiSettings.TRIGGER_AT_OR_ABOVE, destination.triggerMode) }
            choices[3].performClick().assertIsSelected()
            fields[0].performTextReplacement(if (mmol) "4,0" else "72")
            fields[1].performTextReplacement(if (mmol) "11.0" else "198")
            compose.runOnIdle {
                assertEquals(OutboundApiSettings.TRIGGER_OUTSIDE_RANGE, destination.triggerMode)
                assertEquals(72, destination.triggerLowMgdl)
                assertEquals(198, destination.triggerHighMgdl)
                assertTrue(destination.shouldSendForGlucose(72))
                assertFalse(destination.shouldSendForGlucose(73))
                assertFalse(destination.shouldSendForGlucose(197))
                assertTrue(destination.shouldSendForGlucose(198))
            }
        } finally {
            Applic.unit = previous
        }
    }

    private fun capture(name: String, dialog: Boolean = false) {
        val output = File("build/outputs/layout-regressions/$name.png")
        output.parentFile?.mkdirs()
        output.outputStream().use {
            (if (dialog) compose.onNode(isDialog()) else compose.onNodeWithTag("panel")).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
