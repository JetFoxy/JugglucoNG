package tk.glucodata

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.alerts.AlertType

class PersistentAlarmSourceTests {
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

    private fun body(name: String): String = block(name).replace(Regex("\\s+"), " ")

    @Test fun alertPathIsPersistent() {
        assertTrue(body("void mksound(int kind)").contains(
            "effectDurationMs, false, !isWearable && !AlertType.Companion.isLegacyOnlyId(kind));"))
    }

    @Test fun customAlertPathIsPersistent() {
        assertTrue(body("private static void presentCustomAlert(").contains(
            "hapticProfile, effectDurationMs, true, !isWearable);"))
    }

    @Test fun repeatingVibrationHasNoLeadInSilence() {
        val body = body("boolean customAlert, boolean persistentRequested)")
        assertTrue(body.contains("vibratealarm(kind, resolvedHapticProfile, duration, persistent ? 0 : soundDelaySeconds, tk.glucodata.alerts.AlertPersistencePolicy.INSTANCE.vibrationRepeatIndex(persistent));"))
    }

    @Test fun medicationRemindersStayTimed() {
        assertTrue(AlertType.isLegacyOnlyId(AlertType.AMOUNT.id))
        assertTrue(body("void mksound(int kind)").contains("isLegacyOnlyId(kind)"))
    }

    @Test fun headsetButtonsCannotStopAPersistentAlert() {
        val body = body("private void startMediaButtons()")
        assertTrue(body.contains("allowsMediaButtonStop(looping)"))
        assertFalse(body.contains("allowsMediaButtonStop(!looping)"))
    }

    @Test fun leavingATestRestoresItsNotificationAsATest() {
        val body = body("public static void restoreAlarmNotificationIfUnacknowledged()")
        assertTrue(body.contains("asTestAlarm(() -> onenot.makeseparatenotification("))
    }

    @Test fun settingsPreviewStaysTimed() {
        assertTrue(body("public static void playring(Ringtone ring, int duration").contains(
            "onenot.playringhier(ring, duration, sound, flash, vibrate, disturb, kind);"))
        assertTrue(body("private synchronized void playringhier(Ringtone ring, int duration").contains(
            "duration, sound, flash, vibrate, disturb, kind, null, -1L, false, false);"))
    }

    @Test fun alertNotificationIsOngoingAndRepostsOnSwipe() {
        val body = body("int alertTypeId, String deliveryModeOverride, String customAlertId)")
        assertTrue(body.contains(".setOngoing(true)"))
        assertTrue(body.contains("setDeleteIntent("))
        assertTrue(body.contains("AlarmActionReceiver.ACTION_REPOST"))
        assertTrue(body.contains("swipeDismissIntent.setAction(tk.glucodata.receivers.AlarmActionReceiver.ACTION_REPOST);"))
        assertFalse(body.contains("loadNotificationDismissAction"))
        assertFalse(body.contains("AlertNotificationDismissAction"))
        assertFalse(body.contains("deleteAction"))
    }

    @Test fun alertNotificationTapOpensTheAlarmScreen() {
        val body = body("int alertTypeId, String deliveryModeOverride, String customAlertId)")
        assertTrue(body.contains(
            "intent = mkAlarmPendingIntent(alarmGlucoseValue, message, glucose.rate, alertTypeId, customAlertId, currentDeliveryMode);"))
        assertFalse(body.contains("shouldAttemptAlarmWindow(currentDeliveryMode)"))
    }

    @Test fun notificationTapDoesNotAcknowledge() {
        assertFalse(text("Common/src/main/java/tk/glucodata/MainActivity.java").contains("acknowledgeCurrentAlert"))
    }

    @Test fun swipingAnotherNotificationDoesNotStopTheAlarm() {
        assertFalse(text("Common/src/main/java/tk/glucodata/DeleteReceiver.java").contains("Notify.stopalarm()"))
    }

    @Test fun everyDeliveryIsRecorded() {
        assertTrue(Regex("recordDeliveredAlert\\(").findAll(source).count() >= 4)
    }

    @Test fun restoreOnlyRunsWhileTheAlertIsUnacknowledged() {
        val body = body("public static void restoreAlarmNotificationIfUnacknowledged()")
        assertTrue(body.contains("presentedStandardAlertKind"))
        assertTrue(body.contains("presentedCustomAlert"))
        assertTrue(body.contains("isManualTestActive"))
        assertTrue(body.contains("isSnoozed"))
        assertTrue(body.contains("getisalarm"))
    }
}
