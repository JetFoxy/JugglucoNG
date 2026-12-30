package tk.glucodata.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tk.glucodata.drivers.libre3.Libre3ReviewApplication
import tk.glucodata.drivers.libre3.Libre3ReviewNatives
import tk.glucodata.update.AppUpdateUiState
import tk.glucodata.update.AvailableUpdate
import tk.glucodata.update.UpdateArtifact
import tk.glucodata.update.UpdateError
import tk.glucodata.update.UpdateStage

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [33],
    application = Libre3ReviewApplication::class,
    shadows = [Libre3ReviewNatives::class],
    qualifiers = "en-w448dp-h900dp-xhdpi",
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppUpdateBannerTests {
    @get:Rule val compose = createComposeRule()

    private val available = AppUpdateUiState(
        available = AvailableUpdate(
            versionName = "1.3.5-Alpha", versionCode = null, tagName = "v1.3.5-Alpha",
            notes = "", publishedAtMillis = 0, prerelease = true,
            artifact = UpdateArtifact("mobile.apk", "https://example.org/mobile.apk", 48_000_000),
        ),
        bannerDismissed = false,
    )
    private val state = mutableStateOf(available)
    private var views = 0
    private var dismissals = 0

    @Test
    fun dashboardKeepsInstallDetailsAndDismissDistinct() {
        show(AppUpdateCardHost.DASHBOARD, ThemeMode.DARK)
        action("Download and install")
        capture("dashboard-dark")
        action("View").performClick()
        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.runOnIdle {
            assertEquals(1, views)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun narrowDashboardStacksTheFullInstallLabelAboveView() {
        show(AppUpdateCardHost.DASHBOARD, ThemeMode.LIGHT, narrowRtl = true)
        val primary = action("Download and install").getBoundsInRoot()
        assertTrue(action("View").getBoundsInRoot().top >= primary.bottom + 8.dp)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("1.3.5-Alpha", substring = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val version = layout.layoutInput.text.text.indexOf("1.3.5-Alpha")
        assertTrue(layout.getBoundingBox(version).left < layout.getBoundingBox(version + 6).left)
        val size = layout.layoutInput.text.text.indexOf("48 MB")
        assertTrue(layout.getBoundingBox(size).left < layout.getBoundingBox(size + 3).left)
        capture("dashboard-rtl")
    }

    @Test
    fun settingsSeparatesDownloadProgressInstallAndRecovery() {
        show(AppUpdateCardHost.SETTINGS, ThemeMode.LIGHT)
        action("Download")
        compose.onNodeWithText("View").assertDoesNotExist()
        compose.onNodeWithContentDescription("Dismiss").assertDoesNotExist()
        capture("settings")
        state.value = available.copy(stage = UpdateStage.DOWNLOADING, downloadedBytes = 12_000_000, totalBytes = 48_000_000)
        action("Cancel download")
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.25f, 0f..1f))).assertExists()
        capture("progress")
        state.value = available.copy(stage = UpdateStage.VERIFYING)
        compose.onNodeWithText("Cancel download").assertDoesNotExist()
        compose.onNodeWithText("Verifying download").assertIsDisplayed()
        capture("verifying")
        state.value = available.copy(stage = UpdateStage.READY_TO_INSTALL)
        action("Install")
        action("Discard")
        capture("install")
        state.value = state.value.copy(error = UpdateError.INSTALL_PERMISSION)
        action("Open settings")
        compose.onNodeWithText("Install").assertDoesNotExist()
        capture("permission")
        state.value = AppUpdateUiState(error = UpdateError.NETWORK)
        compose.onNodeWithText("Update check failed").assertIsDisplayed()
        capture("error")
        state.value = AppUpdateUiState()
        compose.onNodeWithText("Update check failed").assertDoesNotExist()
    }

    private fun action(label: String) = compose.onNodeWithText(label).assertIsDisplayed().assertHasClickAction()

    private fun show(host: AppUpdateCardHost, theme: ThemeMode, narrowRtl: Boolean = false) {
        compose.setContent {
            JugglucoTheme(theme) {
                CompositionLocalProvider(
                    LocalDensity provides Density(2f, if (narrowRtl) 1.5f else 1f),
                    LocalLayoutDirection provides if (narrowRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Surface(
                        modifier = Modifier.width(if (narrowRtl) 320.dp else 412.dp).testTag("update"),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Box(Modifier.padding(16.dp)) {
                            val dashboard = host == AppUpdateCardHost.DASHBOARD
                            AppUpdateStatusCard(
                                state = state.value,
                                host = host,
                                onDismiss = if (dashboard) ({ dismissals++ }) else null,
                                onViewDetails = if (dashboard) ({ views++ }) else null,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun capture(name: String) {
        val target = File("build/outputs/layout-regressions/update-$name.png")
        target.parentFile?.mkdirs()
        target.outputStream().use {
            compose.onNodeWithTag("update").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
