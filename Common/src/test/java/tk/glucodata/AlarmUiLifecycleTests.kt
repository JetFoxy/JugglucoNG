package tk.glucodata

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmUiLifecycleTests {
    private val root: File by lazy {
        generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .first { File(it, "Common/src/main/java/tk/glucodata/Notify.java").exists() }
    }

    private val source: String by lazy { text("Common/src/main/java/tk/glucodata/Notify.java") }

    private fun text(path: String): String = File(root, path).readText()

    private fun block(signature: String): String {
        val start = source.indexOf(signature)
        check(start >= 0) { signature }
        var depth = 1
        var end = source.indexOf('{', start) + 1
        while (depth > 0) {
            when (source[end++]) { '{' -> depth++; '}' -> depth-- }
        }
        return source.substring(start, end)
    }

    @Test fun leavingTheAlarmScreenRestoresTheNotification() {
        assertTrue(block("public static void setAlarmUiVisible(boolean visible)")
            .replace(Regex("\\s+"), " ").contains("restoreAlarmNotificationIfUnacknowledged()"))
    }

    @Test fun backCannotCloseTheAlarmScreen() {
        assertTrue(text("Common/src/mobile/java/tk/glucodata/ui/AlarmActivity.kt")
            .contains("onBackPressedDispatcher.addCallback(this) { }"))
    }
}
