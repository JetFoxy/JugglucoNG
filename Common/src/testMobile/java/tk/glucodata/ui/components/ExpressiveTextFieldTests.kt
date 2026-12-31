package tk.glucodata.ui.components

import android.app.Application
import android.graphics.Bitmap
import android.view.ContextThemeWrapper
import android.widget.EditText
import android.widget.TextView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tk.glucodata.R
import tk.glucodata.alerts.CustomAlertConfig
import tk.glucodata.ui.alerts.CustomAlertCard
import tk.glucodata.ui.alerts.CardPosition as AlertCardPosition
import tk.glucodata.util
import tk.glucodata.ui.calibration.CalibrationHeroSection
import tk.glucodata.ui.calibration.CustomTimeField
import tk.glucodata.ui.journal.FoodEditorForm
import tk.glucodata.ui.journal.foodEditorDraft
import tk.glucodata.ui.theme.AppTypography

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w480dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExpressiveTextFieldTests {
    @get:Rule val compose = createComposeRule()

    @Test fun clearEditsOnlyTheFocusedDraftAndDisabledPasswordCannotBeRevealed() {
        var draft by mutableStateOf("Example")
        var enabled by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                Column {
                    ExpressiveTextField(draft, { draft = it }, Modifier.testTag("draft"),
                        label = { Text("Name") }, singleLine = true, clearable = true)
                    AccountPasswordField("example", {}, enabled = enabled)
                }
            }
        }
        compose.onNodeWithContentDescription("Clear").assertDoesNotExist()
        compose.onNodeWithTag("draft").requestFocus()
        compose.onNodeWithContentDescription("Clear").performClick()
        compose.runOnIdle { assertEquals("", draft) }
        compose.onNodeWithText("Name").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show password").performClick()
        compose.onNodeWithContentDescription("Hide password").assertIsDisplayed()
        compose.runOnIdle { enabled = false }
        compose.onNodeWithContentDescription("Show password").assertIsNotEnabled()
    }

    @Test fun fieldStatesInLightTheme() = checkFields(largeRtl = false)

    @Test fun fieldStatesOnNarrowDarkRtlWithLargeText() = checkFields(largeRtl = true)

    private fun checkFields(largeRtl: Boolean) {
        val width = if (largeRtl) 320.dp else 412.dp
        var code by mutableStateOf("12")
        compose.setContent {
            MaterialTheme(colorScheme = if (largeRtl) darkColorScheme() else lightColorScheme(),
                typography = AppTypography) {
                CompositionLocalProvider(
                    LocalDensity provides Density(1f, if (largeRtl) 1.5f else 1f),
                    LocalLayoutDirection provides if (largeRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Surface(Modifier.width(width).testTag("form")) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                            ExpressiveTextField("", {}, Modifier.fillMaxWidth().testTag("empty"),
                                label = { Text("Name") }, singleLine = true)
                            ExpressiveTextField("Example", {}, Modifier.fillMaxWidth().testTag("focused"),
                                label = { Text("Label") }, clearable = true, singleLine = true)
                            ExpressiveTextField(code, { code = it }, Modifier.fillMaxWidth().testTag("code"),
                                label = { Text("Pairing code") }, singleLine = true, characterLimit = 4,
                                isError = code.length != 4, supportingText = {
                                    Text(if (code.length == 4) "Ready" else "Enter four digits from the label.")
                                })
                            ExpressiveTextField("Example", {}, Modifier.fillMaxWidth().testTag("disabled"),
                                label = { Text("Account") }, enabled = false, singleLine = true)
                            ExpressiveTextField("Example", {}, Modifier.fillMaxWidth(),
                                label = { Text("Scientific name") }, readOnly = true, singleLine = true)
                            AccountPasswordField("example", {})
                            ExpressiveTextField("Line one\nLine two", {}, Modifier.fillMaxWidth(),
                                label = { Text("Note") }, minLines = 2)
                            AdaptiveFieldRow {
                                ExpressiveTextField("15", {}, Modifier.testTag("time"),
                                    label = { Text("Minute") }, singleLine = true)
                                ExpressiveTextField("25", {}, Modifier.testTag("activity"),
                                    label = { Text("Activity") }, suffix = { Text("%") }, singleLine = true)
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("empty").assertHeightIsAtLeast(56.dp)
        compose.onNodeWithTag("focused").requestFocus()
        compose.onNodeWithContentDescription("Clear").assertIsDisplayed()
        compose.onNodeWithTag("disabled").assertIsNotEnabled()
        compose.onNodeWithText("Read only", useUnmergedTree = true).assertIsDisplayed()
        val error = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)
        compose.onNodeWithTag("code").assert(error)
        compose.onNodeWithText("2/4", useUnmergedTree = true).assertIsDisplayed()
        val time = compose.onNodeWithTag("time").fetchSemanticsNode().boundsInRoot
        val activity = compose.onNodeWithTag("activity").fetchSemanticsNode().boundsInRoot
        if (largeRtl) assertTrue(activity.top >= time.bottom + 20)
        else assertTrue(activity.left >= time.right + 20)
        capture("form", if (largeRtl) "fields-rtl" else "fields-light")
        compose.onNodeWithTag("code").performTextReplacement("1234")
        compose.onNodeWithTag("code").assert(!error)
        compose.onNodeWithText("Ready", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("4/4", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun calibrationFieldsIdentifyUnitsAndPreserveCommaAndIntegerDrafts() {
        var mmol by mutableStateOf(true)
        var draft by mutableStateOf(TextFieldValue(""))
        var parsed = 0f
        compose.setContent {
            MaterialTheme(typography = AppTypography) {
                Box(Modifier.width(288.dp)) {
                    CalibrationHeroSection(
                        userValue = parsed, textValue = draft, step = if (mmol) 0.1f else 1f,
                        isMmol = mmol, originalValue = 0f, isEditMode = false, hasChanged = false,
                        onValueChange = { value, text -> parsed = value; draft = text },
                        view = LocalView.current, compact = true,
                    )
                }
            }
        }
        compose.onNodeWithText("mmol/L", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Glucose (mmol/L)").performTextReplacement("5,4")
        compose.runOnIdle {
            assertEquals("5,4", draft.text)
            assertEquals(5.4f, parsed, 0.001f)
            mmol = false
            draft = TextFieldValue("")
        }
        compose.onNodeWithText("mg/dL", useUnmergedTree = true).assertDoesNotExist()
        val field = compose.onNodeWithContentDescription("Glucose (mg/dL)")
        field.performTextReplacement("108")
        field.performTextReplacement("1.2")
        compose.runOnIdle {
            assertEquals("108", draft.text)
            assertEquals(108f, parsed, 0f)
        }
    }

    @Test fun activeCustomAlertEditsThresholdInMmol() =
        checkActiveCustomAlertThreshold(true, 10.5f, 11f, 4f..28f, 0.1f)

    @Test fun activeCustomAlertEditsThresholdInMgDl() =
        checkActiveCustomAlertThreshold(false, 180f, 190f, 70f..500f, 1f)

    private fun checkActiveCustomAlertThreshold(
        isMmol: Boolean, initial: Float, next: Float, range: ClosedFloatingPointRange<Float>, step: Float
    ) {
        var alert by mutableStateOf(CustomAlertConfig(name = "High", threshold = initial))
        compose.setContent {
            MaterialTheme(typography = AppTypography) {
                CustomAlertCard(
                    alert = alert,
                    isMmol = isMmol,
                    isExpanded = true,
                    position = AlertCardPosition.SINGLE,
                    onToggle = {}, onExpand = {}, onUpdate = { alert = it },
                    onDelete = {}, onPickSound = {},
                )
            }
        }
        val steps = ((range.endInclusive - range.start) / step).toInt() - 1
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(initial, range, steps)))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(next) }
        compose.runOnIdle { assertEquals(next, alert.threshold, 0.001f) }
    }

    @Test fun foodEditorKeepsNumbersAndStepActionsOnANarrowScreen() {
        var draft by mutableStateOf(foodEditorDraft(null, 0).copy(carbsText = "15", absorptionText = "120"))
        compose.setContent {
            MaterialTheme(typography = AppTypography) {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                    Surface(Modifier.width(320.dp).testTag("food")) {
                        FoodEditorForm(food = null, foodMacrosEnabled = true, draft = draft,
                            onDraftChange = { draft = it }, onSave = {}, canSave = false, onDelete = null, onPickColor = {})
                    }
                }
            }
        }
        compose.onNode(hasSetTextAction() and hasText("120")).assertIsDisplayed()
        val increase = RuntimeEnvironment.getApplication().getString(R.string.outbound_api_increase_value)
        compose.onAllNodesWithContentDescription(increase)[0].performClick()
        compose.runOnIdle { assertEquals("20", draft.carbsText) }
        capture("food", "fields-food")
    }

    @Test fun portAndTimeFieldsStandOutOnLightPanels() = checkPanelFields(dark = false)

    @Test fun portAndTimeFieldsStandOutOnDarkPanels() = checkPanelFields(dark = true)

    private fun checkPanelFields(dark: Boolean) {
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme(),
                typography = AppTypography) {
                Surface(Modifier.width(320.dp).testTag("panel"), color = ExpressiveFieldDefaults.panelColor) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("SSL port", Modifier.weight(1f))
                            ExpressiveTextField("8443", {}, Modifier.width(96.dp).testTag("port"), singleLine = true)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            CustomTimeField(12, "Hour", 0..23, {})
                            Text(":", Modifier.padding(horizontal = 8.dp))
                            CustomTimeField(34, "Minute", 0..59, {})
                        }
                    }
                }
            }
        }
        val panel = compose.onNodeWithTag("panel").fetchSemanticsNode().boundsInRoot
        val hour = compose.onNodeWithContentDescription("Hour")
        val minute = compose.onNodeWithContentDescription("Minute")
        val image = capture("panel", if (dark) "fields-panel-dark" else "fields-panel-light")
        // Sample inside the straight edge, clear of the digits and the rounded corners.
        for (field in listOf(compose.onNodeWithTag("port"), hour, minute)) {
            val bounds = field.assertIsNotFocused().fetchSemanticsNode().boundsInRoot
            val x = (bounds.left - panel.left).toInt() + 4
            val y = (bounds.center.y - panel.top).toInt()
            assertNotEquals(image.getPixel(1, y), image.getPixel(x, y))
        }
        minute.requestFocus()
        val focused = minute.assertIsFocused().captureToImage().asAndroidBitmap()
        assertNotEquals(image.getPixel(1, 1), focused.getPixel(4, focused.height / 2))
    }

    private fun capture(tag: String, name: String): Bitmap {
        val output = File("build/outputs/layout-regressions/$name.png")
        output.parentFile?.mkdirs()
        val image = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        output.outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        return image
    }

    @Test fun frameworkEditTextPicksUpThePhoneTheme() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme)
        val field = EditText(context)
        assertTrue(field.minHeight >= 56)
        assertEquals(16, field.paddingStart)
        assertEquals(16, field.paddingEnd)
        assertTrue(field.background.isStateful)
        val label = TextView(context)
        util.labelInput(label, field)
        assertEquals(field.id, label.labelFor)
        assertFalse(field.isSaveEnabled)
    }
}
