package tk.glucodata.data.calibration

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalibrationDiagnosticNoteTextTests {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun context(language: String): Context {
        val configuration = Configuration(app.resources.configuration)
        configuration.setLocale(Locale(language, language.uppercase()))
        return app.createConfigurationContext(configuration)
    }

    @Test
    fun everyDiagnosticNoteKeepsItsEnglishMeaningAndHasSpanishText() {
        val english = context("en")
        val spanish = context("es")
        val notes = diagnosticNoteLiterals()

        assertTrue(notes.size >= 14)
        for (note in notes) {
            assertEquals(note, CalibrationDiagnosticNoteText.resolve(english, note))
            val localized = CalibrationDiagnosticNoteText.resolve(spanish, note)
            assertNotEquals(note, localized)
            assertTrue(note, localized.isNotBlank())
        }
    }

    @Test
    fun unknownDiagnosticNotesPassThrough() {
        val english = context("en")
        assertEquals(
            "Future diagnostic note",
            CalibrationDiagnosticNoteText.resolve(english, "Future diagnostic note"),
        )
        assertEquals("", CalibrationDiagnosticNoteText.resolve(english, null))
    }

    @Test
    fun calibrationPanelResolvesNotesAtDisplayTime() {
        val screen = listOf(
            File("src/mobile/java/tk/glucodata/ui/calibration/CalibrationListScreen.kt"),
            File("Common/src/mobile/java/tk/glucodata/ui/calibration/CalibrationListScreen.kt"),
        ).first(File::isFile).readText()

        assertTrue(screen, screen.contains("CalibrationDiagnosticNoteText.resolve"))
    }

    private fun diagnosticNoteLiterals(): List<String> {
        val sources = listOf(
            "src/main/java/tk/glucodata/data/calibration/CalibrationMath.kt",
            "Common/src/main/java/tk/glucodata/data/calibration/CalibrationMath.kt",
            "src/mobile/java/tk/glucodata/data/calibration/CalibrationManager.kt",
            "Common/src/mobile/java/tk/glucodata/data/calibration/CalibrationManager.kt",
        ).map(::File).filter(File::isFile)

        val noteLiteral = Regex("""note(?:\s*:\s*String)?\s*=\s*"([^"]+)"""")
        return sources.flatMap { file ->
            noteLiteral.findAll(file.readText()).map { it.groupValues[1] }.toList()
        }.distinct()
    }
}
