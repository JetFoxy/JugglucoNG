package tk.glucodata.drivers

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SensorStatusDisplayTests {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun context(language: String, region: String = language.uppercase()): Context {
        val configuration = Configuration(app.resources.configuration)
        configuration.setLocale(Locale(language, region))
        return app.createConfigurationContext(configuration)
    }

    private val english: Context get() = context("en", "US")
    private val spanish: Context get() = context("es", "ES")

    @Test
    fun sharedGattStatusesMapAtTheDisplayBoundary() {
        assertEquals("Connection failed", SensorStatusDisplay.localize(english, "Status=133"))
        assertEquals("Disconnected (7)", SensorStatusDisplay.localize(english, "Status=7"))
        assertEquals("Loss of signal", SensorStatusDisplay.localize(english, "Loss of signal"))
        assertEquals("Disconnected", SensorStatusDisplay.localize(english, "resetdataptr"))
        assertEquals(
            english.getString(tk.glucodata.R.string.aidex_searching_sensors),
            SensorStatusDisplay.localize(english, "Searching for sensors"),
        )
    }

    @Test
    fun aiDexConnectionStatusesKeepEnglishCanonicalWording() {
        val cases = mapOf(
            "Connected" to "Connected",
            "Connected (broadcast fallback)" to "Connected (broadcast fallback)",
            "Disconnected" to "Disconnected",
            "Connecting..." to "Connecting…",
            "Reconnecting" to "Reconnecting…",
            "Recovering connection" to "Reconnecting…",
            "Scanning for broadcasts..." to "Scanning for broadcasts...",
            "Broadcast Mode — Receiving" to "Broadcast Mode — Receiving",
            "Broadcast Mode" to "Broadcast Mode",
            "Broadcast Only" to "Broadcast Only",
            "Unpaired — tap Pair to reconnect" to "Unpaired — tap Pair to reconnect",
            "Paused" to "Paused",
            "Bonding..." to "Bonding...",
            "Pairing..." to "Pairing...",
            "Discovering services..." to "Discovering services",
            "Configuring notifications..." to "Configuring notifications...",
            "Key exchange..." to "Key exchange...",
            "Fetching history..." to "Fetching history...",
            "Fetching history... 3/10" to "Fetching history... 3/10",
            "Storing history..." to "Storing history...",
            "Storing history... 4/10" to "Storing history... 4/10",
            "Waiting for first valid reading" to "Waiting for first valid reading",
            "Connected — Warmup 5m" to "Connected — Warmup 5m",
            "Connected (broadcast fallback) — Warmup extended 12m" to
                "Connected (broadcast fallback) — Warmup extended 12m",
            "Connected — No valid data yet" to "Connected — No valid data yet",
            "Receiving" to "Receiving",
            "Pairing cancelled — tap to retry" to "Pairing cancelled — tap to retry",
            "Pair rejected — Broadcast Only" to "Pair rejected — Broadcast Only",
            "Broadcast fallback" to "Broadcast fallback",
            "Unpair not confirmed — key retained" to "Unpair not confirmed — key retained",
            "Pairing key unavailable — Broadcast Only" to
                "Pairing key unavailable — Broadcast Only",
            "Unpaired — Broadcast Only" to "Unpaired — Broadcast Only",
            "Unpair failed — key retained" to "Unpair failed — key retained",
            "Connect before unpairing — key retained" to
                "Connect before unpairing — key retained",
            "Unpairing..." to "Unpairing...",
            "Re-pairing..." to "Re-pairing...",
        )

        for ((raw, expected) in cases) {
            assertEquals(raw, expected, SensorStatusDisplay.localize(english, raw))
        }
    }

    @Test
    fun aiDexStatusesAreSpanishWithoutChangingDriverLiterals() {
        assertEquals("Conectado", SensorStatusDisplay.localize(spanish, "Connected"))
        assertEquals(
            "Conectado (respaldo por transmisión)",
            SensorStatusDisplay.localize(spanish, "Connected (broadcast fallback)"),
        )
        assertEquals("Desconectado", SensorStatusDisplay.localize(spanish, "Disconnected"))
        assertEquals("En pausa", SensorStatusDisplay.localize(spanish, "Paused"))
        assertEquals(
            "Buscando transmisiones…",
            SensorStatusDisplay.localize(spanish, "Scanning for broadcasts..."),
        )
        assertEquals(
            "Modo transmisión — Recibiendo",
            SensorStatusDisplay.localize(spanish, "Broadcast Mode — Receiving"),
        )
        assertEquals("Modo transmisión", SensorStatusDisplay.localize(spanish, "Broadcast Mode"))
        assertEquals("Solo transmisión", SensorStatusDisplay.localize(spanish, "Broadcast Only"))
        assertEquals(
            "Descargando historial… 3/10",
            SensorStatusDisplay.localize(spanish, "Fetching history... 3/10"),
        )
        assertEquals(
            "Guardando historial… 4/10",
            SensorStatusDisplay.localize(spanish, "Storing history... 4/10"),
        )
        assertEquals(
            "Esperando la primera lectura válida",
            SensorStatusDisplay.localize(spanish, "Waiting for first valid reading"),
        )

        val warmup = SensorStatusDisplay.localize(spanish, "Connected — Warmup 5m")
        assertTrue(warmup, warmup.startsWith("Conectado"))
        assertTrue(warmup, warmup.contains("Calentamiento"))
        assertTrue(warmup, warmup.endsWith("5 min"))
        assertFalse(warmup, warmup.contains("Warmup"))

        val extended = SensorStatusDisplay.localize(
            spanish,
            "Connected (broadcast fallback) — Warmup extended 12m",
        )
        assertTrue(extended, extended.contains("Calentamiento ampliado"))
        assertTrue(extended, extended.contains("12 min"))

        val noData = SensorStatusDisplay.localize(spanish, "Connected — No valid data yet")
        assertTrue(noData, noData.contains("Aún no hay datos válidos"))
        assertFalse(noData, noData.contains("No valid data"))
    }

    @Test
    fun unknownStatusesAndCanonicalDriverLiteralsRemainUntouched() {
        assertEquals("DP OK: 7", SensorStatusDisplay.localize(english, "DP OK: 7"))
        assertEquals("", SensorStatusDisplay.localize(english, null))

        val aidex = sourceFile(
            "src/main/java/tk/glucodata/drivers/aidex/native/ble/AiDexBleManager.kt",
            "Common/src/main/java/tk/glucodata/drivers/aidex/native/ble/AiDexBleManager.kt",
        ).readText()
        assertTrue(aidex, aidex.contains("constatstatusstr == \"Connected\""))
        assertTrue(aidex, aidex.contains("constatstatusstr = \"Connected\""))
        assertTrue(aidex, aidex.contains("\"Disconnected\""))
        assertTrue(aidex, aidex.contains("CONNECTED_BROADCAST_FALLBACK_STATUS"))
        assertTrue(aidex, aidex.contains("POST_RESET_WAITING_STATUS"))

        val bluetooth = sourceFile(
            "src/main/java/tk/glucodata/SensorBluetooth.java",
            "Common/src/main/java/tk/glucodata/SensorBluetooth.java",
        ).readText()
        assertTrue(bluetooth, bluetooth.contains("cb.constatstatusstr = \"Searching for sensors\""))
    }

    @Test
    fun presentationBoundariesUseTheSharedMapper() {
        val viewModel = sourceFile(
            "src/mobile/java/tk/glucodata/ui/viewmodel/SensorViewModel.kt",
            "Common/src/mobile/java/tk/glucodata/ui/viewmodel/SensorViewModel.kt",
        ).readText()
        assertTrue(viewModel, viewModel.contains("SensorStatusDisplay.localize"))

        val dashboard = sourceFile(
            "src/mobile/java/tk/glucodata/ui/util/DashboardSensorStatus.kt",
            "Common/src/mobile/java/tk/glucodata/ui/util/DashboardSensorStatus.kt",
        ).readText()
        assertTrue(dashboard, dashboard.contains("SensorStatusDisplay.localize"))

        val wear = sourceFile(
            "src/wear/java/tk/glucodata/ui/screens/SensorPresentation.kt",
            "Common/src/wear/java/tk/glucodata/ui/screens/SensorPresentation.kt",
        ).readText()
        assertTrue(wear, wear.contains("SensorStatusDisplay.localize"))

        val notification = sourceFile(
            "src/main/java/tk/glucodata/Notify.java",
            "Common/src/main/java/tk/glucodata/Notify.java",
        ).readText()
        assertTrue(notification, notification.contains("SensorStatusDisplay.localize"))

        val dexcom = sourceFile(
            "src/main/java/tk/glucodata/share/DexcomShareUploader.kt",
            "Common/src/main/java/tk/glucodata/share/DexcomShareUploader.kt",
        ).readText()
        assertTrue(dexcom, dexcom.contains("context.getString(R.string.status_connected)"))
        assertFalse(dexcom, dexcom.contains("Result(true, \"Connected\")"))
    }

    private fun sourceFile(vararg candidates: String): File =
        candidates.map(::File).first { it.isFile }
}
