package tk.glucodata.alerts

import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import java.util.function.BooleanSupplier
import tk.glucodata.Applic
import tk.glucodata.Log
import tk.glucodata.RestrictedMode

/** One session per playing tone. Never route a late button to a global "current" alarm. */
class AlertMediaButtons internal constructor(
    private val playing: BooleanSupplier? = null,
    private val allowed: () -> Boolean,
    private val silence: Runnable
) : MediaSession.Callback(), AutoCloseable {
    private var session: MediaSession? = null
    @Volatile private var closed = false

    companion object {
        @JvmStatic
        fun start(playing: BooleanSupplier? = null, silence: Runnable): AlertMediaButtons? {
            val buttons = AlertMediaButtons(playing, {
                AlertRepository.mediaButtonSilence && RestrictedMode.allowsAlarmStop()
            }, silence)
            try {
                if (!buttons.allowed()) return null
                val session = MediaSession(Applic.app, "AlertTone")
                buttons.session = session
                session.setCallback(buttons, buttons.handler)
                session.setPlaybackState(PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .build())
                session.isActive = true
                if (playing != null) buttons.schedulePlaybackCheck()
                return buttons
            } catch (e: RuntimeException) {
                buttons.close()
                Log.stack("AlertMediaButtons", "start", e)
                return null
            }
        }
    }

    // Ringtone has no completion listener. Only poll the non-looping fallback and
    // preview, and recheck on dispatch so a press between polls cannot mute a finished tone.
    private val handler = Handler(Looper.getMainLooper())
    private val checkPlayback = object : Runnable {
        override fun run() {
            if (stillPlaying()) schedulePlaybackCheck()
        }
    }

    private fun schedulePlaybackCheck() {
        handler.postDelayed(checkPlayback, 250L)
    }

    private fun stillPlaying(): Boolean {
        if (closed) return false
        try {
            if (playing == null || playing.asBoolean) return true
        } catch (e: RuntimeException) {
            Log.stack("AlertMediaButtons", "isPlaying", e)
        }
        close()
        return false
    }

    // Only explicit key presses. A transport pause from another app isn't an acknowledgement.
    @Suppress("DEPRECATION")
    override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
        if (closed || mediaButtonIntent.action != Intent.ACTION_MEDIA_BUTTON) return false
        val event = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0 || event.isCanceled) return false
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> Unit
            else -> return false
        }
        if (!stillPlaying() || !allowed()) return false
        silence.run()
        return true
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacks(checkPlayback)
        try {
            session?.release()
        } catch (e: RuntimeException) {
            Log.stack("AlertMediaButtons", "release", e)
        }
        session = null
    }
}
