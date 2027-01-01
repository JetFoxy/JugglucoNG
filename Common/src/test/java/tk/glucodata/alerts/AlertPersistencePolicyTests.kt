package tk.glucodata.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertPersistencePolicyTests {
    @Test fun persistentAlarmRingsUntilAcknowledged() {
        assertTrue(AlertPersistencePolicy.ringsUntilAcknowledged(true))
        assertFalse(AlertPersistencePolicy.ringsUntilAcknowledged(false))
    }

    @Test fun persistentAlarmVibrationRepeatsFromTheStart() {
        assertEquals(0, AlertPersistencePolicy.vibrationRepeatIndex(true))
        assertEquals(-1, AlertPersistencePolicy.vibrationRepeatIndex(false))
    }

    @Test fun persistentAlarmHasNoAutomaticStop() {
        assertFalse(AlertPersistencePolicy.schedulesAutomaticStop(true))
        assertTrue(AlertPersistencePolicy.schedulesAutomaticStop(false))
    }

    @Test fun mediaButtonsCannotSilenceAPersistentAlarm() {
        assertFalse(AlertPersistencePolicy.allowsMediaButtonStop(true))
        assertTrue(AlertPersistencePolicy.allowsMediaButtonStop(false))
    }
}
