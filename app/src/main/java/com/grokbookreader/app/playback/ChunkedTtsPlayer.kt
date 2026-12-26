package com.grokbookreader.app.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class ChunkedTtsPlayer(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cacheDir = File(appContext.cacheDir, "tts").apply { mkdirs() }
    private val mutex = Mutex()

    private var player: MediaPlayer? = null
    private var playJob: Job? = null
    private var paused = false
    private var stopped = true
    private var completion: CompletableDeferred<Unit>? = null
    private var focusRequest: AudioFocusRequest? = null

    var onChunkStarted: ((index: Int, total: Int) -> Unit)? = null
    var onFinished: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    val isPlaying: Boolean get() = player?.isPlaying == true
    val isPaused: Boolean get() = paused && !stopped

    fun play(
        chunks: List<String>,
        synthesize: suspend (String) -> ByteArray,
    ) {
        stopInternal(notify = false)
        if (chunks.isEmpty()) {
            onError?.invoke("Nothing to speak.")
            return
        }
        stopped = false
        paused = false
        requestFocus()
        playJob = scope.launch(Dispatchers.IO) {
            try {
                var nextAudio = async { synthesizeToFile(chunks[0], synthesize, 0) }
                for (index in chunks.indices) {
                    if (stopped) break
                    val file = nextAudio.await()
                    if (index + 1 < chunks.size) {
                        nextAudio = async { synthesizeToFile(chunks[index + 1], synthesize, index + 1) }
                    }
                    withContext(Dispatchers.Main) {
                        onChunkStarted?.invoke(index, chunks.size)
                    }
                    playFile(file)
                    file.delete()
                }
                if (!stopped) {
                    withContext(Dispatchers.Main) { onFinished?.invoke() }
                }
            } catch (error: Exception) {
                if (!stopped) {
                    withContext(Dispatchers.Main) {
                        onError?.invoke(error.message ?: "Playback failed.")
                    }
                }
            } finally {
                abandonFocus()
            }
        }
    }

    fun pause() {
        paused = true
        player?.pause()
        abandonFocus()
    }

    fun resume() {
        if (!paused) return
        paused = false
        requestFocus()
        player?.start()
    }

    fun stop() {
        stopInternal(notify = false)
    }

    private fun stopInternal(notify: Boolean) {
        stopped = true
        paused = false
        playJob?.cancel()
        playJob = null
        completion?.complete(Unit)
        completion = null
        player?.runCatching {
            stop()
            release()
        }
        player = null
        cacheDir.listFiles()?.forEach { it.delete() }
        abandonFocus()
        if (notify) onFinished?.invoke()
    }

    private suspend fun synthesizeToFile(
        text: String,
        synthesize: suspend (String) -> ByteArray,
        index: Int,
    ): File {
        val bytes = synthesize(text)
        val file = File(cacheDir, "chunk-$index-${System.nanoTime()}.mp3")
        file.writeBytes(bytes)
        return file
    }

    private suspend fun playFile(file: File) {
        mutex.withLock {
            if (stopped) return
            val done = CompletableDeferred<Unit>()
            completion = done
            withContext(Dispatchers.Main) {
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
                        done.complete(Unit)
                    }
                    setOnErrorListener { _, _, _ ->
                        done.complete(Unit)
                        true
                    }
                    prepare()
                    if (!paused && !stopped) start()
                }
            }
            done.await()
            withContext(Dispatchers.Main) {
                player?.release()
                player = null
            }
        }
    }

    private fun requestFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener { change ->
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS,
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                        -> pause()
                        AudioManager.AUDIOFOCUS_GAIN -> if (paused && !stopped) resume()
                    }
                }
                .build()
            focusRequest = request
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS ||
                        change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    ) {
                        pause()
                    }
                },
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
    }

    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
    }
}
