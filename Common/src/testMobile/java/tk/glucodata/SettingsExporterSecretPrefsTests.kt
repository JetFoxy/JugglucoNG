package tk.glucodata

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tk.glucodata.data.SettingsExporter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SettingsExporterSecretPrefsTests.TestApplication::class)
class SettingsExporterSecretPrefsTests {

    class TestApplication : Applic() {
        override fun onCreate() { /* No native initialization in the JVM harness. */ }
    }

    private fun stringEntry(value: String): JSONObject =
        JSONObject().put("type", "string").put("value", value)

    @Test fun webhookSecretsStayLocal() {
        assertTrue(SettingsExporter.isSecretPreferenceFile("glucifer_sender"))
        val safe = SettingsExporter.redactWebhookUrls(
            """[{"preset":"glucifer","url":"secret","enabled":true},{"preset":"custom","url":"keep"}]"""
        )
        assertFalse(safe.contains("secret"))
        assertTrue(safe.contains("keep"))
        assertFalse(org.json.JSONArray(safe).getJSONObject(0).getBoolean("enabled"))
    }

    @Test fun fullPreferenceExportOmitsWebhookCredentialsFromValuesAndRawXml() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val url = "https://ha.example/api/webhook/private-test-credential"
        context.getSharedPreferences("glucifer_sender", 0).edit()
            .putString("history:phone", JSONObject().put("receiver", url).toString()).commit()
        val ha = OutboundApiSettings.createDestination(OutboundApiSettings.PRESET_GLUCIFER).copy(id = "phone", url = url)
        val custom = OutboundApiSettings.createDestination(OutboundApiSettings.PRESET_CUSTOM_JSON).copy(url = "https://keep.example")
        OutboundApiSettings.save(context, OutboundApiSettings.Config(true, listOf(ha, custom)))
        val prefsDir = java.io.File(context.applicationInfo.dataDir, "shared_prefs").apply { mkdirs() }
        // Robolectric preferences are in-memory; supply the matching disk files too.
        java.io.File(prefsDir, "glucifer_sender.xml").writeText("<map><string name=\"receiver\">$url</string></map>")
        java.io.File(prefsDir, "outbound_api.xml").writeText("<map><string name=\"url\">$url</string></map>")

        val exported = SettingsExporter.buildSharedPreferences(context)
        assertFalse(exported.has("glucifer_sender"))
        val outbound = exported.getJSONObject("outbound_api")
        assertFalse(outbound.has("rawXmlBase64"))
        assertFalse(exported.toString().contains("private-test-credential"))
        val safe = org.json.JSONArray(outbound.getJSONObject("values").getJSONObject("destinations_json").getString("value"))
        assertEquals("", safe.getJSONObject(0).getString("url"))
        assertFalse(safe.getJSONObject(0).getBoolean("enabled"))
        assertEquals("https://keep.example", safe.getJSONObject(1).getString("url"))
        assertTrue(context.getSharedPreferences("outbound_api", 0).getString("destinations_json", "")!!.contains("private-test-credential"))

        assertTrue(OutboundApiSettings.load(context).findDestination("phone")!!.enabled)
        SettingsExporter.importSharedPreferences(context, exported)
        val restored = OutboundApiSettings.load(context).findDestination("phone")!!
        assertFalse(restored.enabled)
        assertEquals("", restored.url)
        val reconnected = restored.copy(enabled = true, url = url)
        assertTrue(reconnected.isReady())
        assertEquals("phone", reconnected.id)
    }

    @Test
    fun vendorCredentialPreferencesAreNeverExported() {
        assertTrue(SettingsExporter.isSecretPreferenceFile("lumiflex_cloud"))
        assertTrue(SettingsExporter.isSecretPreferenceFile("ican_cloud"))
        assertTrue(SettingsExporter.isSecretPreferenceFile("dexcom_share"))
        assertTrue(SettingsExporter.isSecretPreferenceFile(tk.glucodata.RestrictedMode.PREFS_NAME))
        assertFalse(SettingsExporter.isSecretPreferenceFile("tk.glucodata_preferences"))
    }

    @Test
    fun legacyBackupCannotRestoreSecretPreferences() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("lumiflex_cloud", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("tk.glucodata_preferences", Context.MODE_PRIVATE).edit().clear().commit()

        val payload = JSONObject()
            .put(
                "lumiflex_cloud",
                JSONObject().put(
                    "values",
                    JSONObject().put("lumiflex_cloud_token", stringEntry("s3cret")),
                ),
            )
            .put(
                "tk.glucodata_preferences",
                JSONObject().put(
                    "values",
                    JSONObject().put("some_key", stringEntry("keep")),
                ),
            )

        SettingsExporter.importSharedPreferences(context, payload)

        assertFalse(
            context.getSharedPreferences("lumiflex_cloud", Context.MODE_PRIVATE)
                .contains("lumiflex_cloud_token"),
        )
        assertEquals(
            "keep",
            context.getSharedPreferences("tk.glucodata_preferences", Context.MODE_PRIVATE)
                .getString("some_key", ""),
        )
    }
}
