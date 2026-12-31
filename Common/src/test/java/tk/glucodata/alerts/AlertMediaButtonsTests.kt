package tk.glucodata.alerts

import android.content.Intent
import android.view.KeyEvent
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import tk.glucodata.Applic
import tk.glucodata.RestrictedMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AlertVolumeTestApplication::class)
class AlertMediaButtonsTests {
    @Before fun prepare() {
        Applic.app = RuntimeEnvironment.getApplication() as AlertVolumeTestApplication
        clearRestrictions()
    }

    @After fun clearRestrictions() {
        RestrictedMode.update(Applic.app) { it.copy(enabled = false, allowAlarmStop = false) }
    }

    private fun press(code: Int, action: Int = KeyEvent.ACTION_DOWN, repeats: Int = 0) =
        Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(1, 2, action, code, repeats))

    @Test fun sessionIsInherentButRespectsRestrictionsAtCreationAndDispatch() {
        var calls = 0
        val buttons = checkNotNull(AlertMediaButtons.start { calls++ })
        try {
            assertTrue(buttons.onMediaButtonEvent(press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)))
            RestrictedMode.update(Applic.app) { it.copy(enabled = true, allowAlarmStop = false) }
            RestrictedMode.lock()
            assertNull(AlertMediaButtons.start { fail() })
            assertFalse(buttons.onMediaButtonEvent(press(KeyEvent.KEYCODE_MEDIA_PLAY)))
            assertEquals(1, calls)
            RestrictedMode.update(Applic.app) { it.copy(allowAlarmStop = true) }
            val permitted = checkNotNull(AlertMediaButtons.start { calls++ })
            try {
                assertTrue(permitted.onMediaButtonEvent(press(KeyEvent.KEYCODE_MEDIA_PAUSE)))
                assertEquals(2, calls)
            } finally {
                permitted.close()
            }
        } finally {
            buttons.close()
        }
    }

    @Test fun onlyFirstPlayPauseOrHeadsetDownIsEligible() {
        var calls = 0
        val buttons = AlertMediaButtons(allowed = { true }) { calls++ }
        for (code in listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)) {
            assertTrue(buttons.onMediaButtonEvent(press(code)))
            assertFalse(buttons.onMediaButtonEvent(press(code, KeyEvent.ACTION_UP)))
            assertFalse(buttons.onMediaButtonEvent(press(code, repeats = 1)))
        }
        assertFalse(buttons.onMediaButtonEvent(press(KeyEvent.KEYCODE_MEDIA_NEXT)))
        assertFalse(buttons.onMediaButtonEvent(press(KeyEvent.KEYCODE_VOLUME_DOWN)))
        assertFalse(buttons.onMediaButtonEvent(Intent(Intent.ACTION_MEDIA_BUTTON)))
        buttons.onPause()
        assertEquals(4, calls)
    }

    @Test fun finishedRingtoneReleasesControlsWithoutStoppingAlert() {
        var playing = true
        val buttons = checkNotNull(AlertMediaButtons.start({ playing }) { fail() })
        playing = false
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        // No callback should revive the released session even if the ringtone is reused.
        playing = true
        assertFalse(buttons.onMediaButtonEvent(press(KeyEvent.KEYCODE_MEDIA_PLAY)))
        buttons.close()
    }

    @Test fun finishedRingtoneDoesNotConsumePressBeforeNextPoll() {
        val buttons = AlertMediaButtons({ false }, { true }) { fail() }
        assertFalse(buttons.onMediaButtonEvent(press(KeyEvent.KEYCODE_MEDIA_PAUSE)))
    }

    @Test fun restrictionOrLateCallbackCannotSilenceAnotherTone() {
        var allowed = true
        val old = AlertMediaButtons(allowed = { allowed }) { fail() }
        allowed = false
        assertFalse(old.onMediaButtonEvent(press(KeyEvent.KEYCODE_MEDIA_PAUSE)))
        old.close()
        allowed = true
        assertFalse(old.onMediaButtonEvent(press(KeyEvent.KEYCODE_MEDIA_PAUSE)))
    }
}
