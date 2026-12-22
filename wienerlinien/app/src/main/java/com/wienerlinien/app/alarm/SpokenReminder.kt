package com.wienerlinien.app.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer

/**
 * Plays departure reminders from the ElevenLabs clips in assets/speech.
 * A reminder is a line clip ("Line U 1.") followed by a minutes clip ("Departs in three minutes.").
 */
object SpokenReminder {

    /** The clips come from the free ElevenLabs plan: non-commercial use only, and the credit must stay visible. */
    const val CREDIT = "Voice by elevenlabs.io"

    private const val CLIP_DIR = "speech"
    private const val PREFS_NAME = "wienerlinien_spoken_reminder"
    private const val KEY_ENABLED = "enabled"

    // MediaPlayer stops if it is garbage collected during playback.
    private var player: MediaPlayer? = null
    private var onDone: (() -> Unit)? = null

    internal fun clipNames(line: String, minutes: Int) =
        listOf("line_${line.trim().uppercase()}.mp3", "minutes_$minutes.mp3")

    fun isAvailable(context: Context, line: String, minutes: Int): Boolean =
        context.assets.list(CLIP_DIR).orEmpty().toSet().containsAll(clipNames(line, minutes))

    /** Off by default: a phone that talks in public must be the user's choice. */
    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()

    fun speak(context: Context, line: String, minutes: Int, onDone: () -> Unit = {}) {
        player?.release()
        player = null
        // An interrupted reminder is done too: its broadcast must still finish.
        finishCurrent()
        this.onDone = onDone
        playAll(context, clipNames(line, minutes))
    }

    private fun finishCurrent() {
        val done = onDone
        onDone = null
        done?.invoke()
    }

    private fun playAll(context: Context, clips: List<String>) {
        val clip = clips.firstOrNull() ?: return finishCurrent()
        val current = MediaPlayer()
        player = current

        fun finish(next: List<String>) {
            current.release()
            if (player === current) player = null
            playAll(context, next)
        }

        try {
            // The notification stream keeps silent mode and Do Not Disturb in control.
            current.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            context.assets.openFd("$CLIP_DIR/$clip").use {
                current.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            current.setOnCompletionListener { finish(clips.drop(1)) }
            current.setOnErrorListener { _, _, _ ->
                finish(emptyList())
                true
            }
            current.prepare()
            current.start()
        } catch (_: Exception) {
            finish(emptyList())
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
