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
    private var chunkTexts: List<String> = emptyList()
    private var chunkIndex: Int = 0
    private var chunkDurationsMs: MutableList<Long?> = mutableListOf()
    private var currentDurationMs: Long = 0L
    private var speechSpeed: Float = 1.0f

    var onChunkStarted: ((index: Int, total: Int, durationMs: Long) -> Unit)? = null
    var onChunkProgress: ((index: Int, positionMs: Long, durationMs: Long) -> Unit)? = null
    var onChunkFinished: ((index: Int, total: Int) -> Unit)? = null
    var onFinished: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    val isPlaying: Boolean get() = player?.isPlaying == true
    val isPaused: Boolean get() = paused && !stopped

    fun play(
        chunks: List<String>,
        synthesize: suspend (String) -> ByteArray,
        preparedAudio: List<ByteArray> = emptyList(),
        speed: Float = 1.0f,
    ) {
        stopInternal(notify = false)
        if (chunks.isEmpty()) {
            onError?.invoke("Nothing to speak.")
            return
        }
        stopped = false
        paused = false
        speechSpeed = speed
        chunkTexts = chunks
        chunkIndex = 0
        chunkDurationsMs = MutableList(chunks.size) { null }
        currentDurationMs = 0L
        requestFocus()
        playJob = scope.launch(Dispatchers.IO) {
            try {
                var nextAudio = async { audioFileFor(chunks[0], preparedAudio.getOrNull(0), synthesize, 0) }
                for (index in chunks.indices) {
                    if (stopped) break
                    val file = nextAudio.await()
                    if (index + 1 < chunks.size) {
                        nextAudio = async {
                            audioFileFor(
                                chunks[index + 1],
                                preparedAudio.getOrNull(index + 1),
                                synthesize,
                                index + 1,
                            )
                        }
                    }
                    chunkIndex = index
                    playFile(file, index, chunks.size)
                    file.delete()
                    if (!stopped) {
                        withContext(Dispatchers.Main) {
                            onChunkFinished?.invoke(index, chunks.size)
                        }
                    }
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

    fun remainingPlaybackMs(): Long {
        if (stopped || chunkTexts.isEmpty()) return 0L
        val position = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
        val duration = currentDurationMs.takeIf { it > 0L }
            ?: chunkDurationsMs.getOrNull(chunkIndex)
            ?: PrefetchTrigger.estimateDurationMs(chunkTexts.getOrElse(chunkIndex) { "" }, speechSpeed)
        val currentRemaining = (duration - position).coerceAtLeast(0L)
        val remainingTexts = chunkTexts.drop(chunkIndex + 1)
        val remainingKnown = remainingTexts.indices.map { offset ->
            chunkDurationsMs.getOrNull(chunkIndex + 1 + offset)
        }
        return PrefetchTrigger.remainingMs(
            currentRemainingMs = currentRemaining,
            remainingChunkTexts = remainingTexts,
            knownDurationsMs = remainingKnown,
            speed = speechSpeed,
        )
    }

    fun isFinalChunkPlaying(): Boolean =
        !stopped && chunkTexts.isNotEmpty() && chunkIndex >= chunkTexts.lastIndex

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
        chunkTexts = emptyList()
        chunkIndex = 0
        chunkDurationsMs = mutableListOf()
        currentDurationMs = 0L
        abandonFocus()
        if (notify) onFinished?.invoke()
    }

    private suspend fun audioFileFor(
        text: String,
        prepared: ByteArray?,
        synthesize: suspend (String) -> ByteArray,
        index: Int,
    ): File {
        val bytes = prepared ?: synthesize(text)
        val file = File(cacheDir, "chunk-$index-${System.nanoTime()}.mp3")
        file.writeBytes(bytes)
        return file
    }

    private suspend fun playFile(file: File, index: Int, total: Int) {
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
                    currentDurationMs = duration.toLong().coerceAtLeast(0L)
                    if (index in chunkDurationsMs.indices) {
                        chunkDurationsMs[index] = currentDurationMs
                    }
                    if (!paused && !stopped) start()
                }
                onChunkStarted?.invoke(index, total, currentDurationMs)
            }
            while (!done.isCompleted && !stopped) {
                if (!paused) {
                    val positionMs = withContext(Dispatchers.Main) {
                        runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
                    }
                    withContext(Dispatchers.Main) {
                        onChunkProgress?.invoke(index, positionMs, currentDurationMs)
                    }
                }
                kotlinx.coroutines.withTimeoutOrNull(100L) { done.await() }
            }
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
