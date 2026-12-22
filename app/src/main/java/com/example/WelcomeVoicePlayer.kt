package com.example

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log

/**
 * Plays the bundled neutral-tone Persian female voice greeting
 * ("کاربر عزیز خوش آمدید.") offline right after registration finishes.
 */
object WelcomeVoicePlayer {

    private const val TAG = "WelcomeVoicePlayer"

    @Volatile
    private var activePlayer: MediaPlayer? = null

    @Volatile
    var lastTriggeredAtMs: Long = 0L
        internal set

    @Synchronized
    fun playWelcomeVoice(context: Context): Boolean {
        val appContext = context.applicationContext
        lastTriggeredAtMs = System.currentTimeMillis()
        releaseActivePlayerLocked()

        return runCatching {
            val afd = appContext.resources.openRawResourceFd(R.raw.welcome_voice_fa)
                ?: return false
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()

                player.setOnPreparedListener { mp ->
                    runCatching { mp.start() }
                        .onFailure { err ->
                            Log.w(TAG, "Failed to start welcome voice playback", err)
                            releaseIfCurrent(mp)
                        }
                }
                player.setOnCompletionListener { mp ->
                    releaseIfCurrent(mp)
                }
                player.setOnErrorListener { mp, _, _ ->
                    releaseIfCurrent(mp)
                    true
                }

                activePlayer = player
                player.prepareAsync()
                true
            } catch (e: Exception) {
                runCatching { afd.close() }
                runCatching { player.release() }
                if (activePlayer === player) {
                    activePlayer = null
                }
                throw e
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to play welcome voice", err)
        }.getOrDefault(false)
    }

    @Synchronized
    fun stop() {
        releaseActivePlayerLocked()
    }

    @Synchronized
    private fun releaseIfCurrent(player: MediaPlayer) {
        if (activePlayer === player) {
            releaseActivePlayerLocked()
        } else {
            runCatching { player.release() }
        }
    }

    private fun releaseActivePlayerLocked() {
        val player = activePlayer ?: return
        activePlayer = null
        runCatching {
            if (player.isPlaying) {
                player.stop()
            }
        }
        runCatching { player.release() }
    }
}
