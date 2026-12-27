package com.grokbookreader.app.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File

class SavedPagePlayer(context: Context) {
    private val appContext = context.applicationContext
    private var player: MediaPlayer? = null
    private var files: List<File> = emptyList()
    private var index = 0
    private var paused = false

    var onFinished: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    val isPlaying: Boolean get() = player?.isPlaying == true
    val isPaused: Boolean get() = paused && player != null

    fun play(audioFiles: List<File>) {
        stop()
        if (audioFiles.isEmpty() || audioFiles.any { !it.isFile }) {
            onError?.invoke("Saved audio is missing.")
            return
        }
        files = audioFiles
        index = 0
        paused = false
        playCurrent()
    }

    fun pause() {
        if (player?.isPlaying == true) {
            player?.pause()
            paused = true
        }
    }

    fun resume() {
        if (!paused) return
        paused = false
        player?.start()
    }

    fun stop() {
        paused = false
        files = emptyList()
        index = 0
        player?.runCatching {
            stop()
            release()
        }
        player = null
    }

    private fun playCurrent() {
        val file = files.getOrNull(index) ?: run {
            stop()
            onFinished?.invoke()
            return
        }
        player?.release()
        player = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            setDataSource(file.absolutePath)
            setOnCompletionListener {
                index += 1
                if (index >= files.size) {
                    stop()
                    onFinished?.invoke()
                } else {
                    playCurrent()
                }
            }
            setOnErrorListener { _, _, _ ->
                stop()
                onError?.invoke("Could not play saved audio.")
                true
            }
            prepare()
            start()
        }
    }
}
