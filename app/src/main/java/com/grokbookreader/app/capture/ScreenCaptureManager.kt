package com.grokbookreader.app.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicOcrMerger
import com.grokbookreader.app.comic.ComicOcrTiles
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicTextOrientation
import com.grokbookreader.app.data.ComicOcrScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ScreenCaptureManager(private val context: Context) {
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val scriptRecognizers = mutableMapOf<ComicOcrScript, TextRecognizer>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureMutex = Mutex()
    private val frameLock = Any()
    private var latestFrame: Bitmap? = null
    private var frameSequence = 0L
    private var displayWidth = 0
    private var displayHeight = 0
    private var displayDensity = 0

    var onProjectionStopped: (() -> Unit)? = null

    val isReady: Boolean get() = mediaProjection != null

    fun start(resultCode: Int, data: Intent) {
        stopProjection()
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("Screen capture permission was not granted.")
        projection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    if (mediaProjection !== projection) return
                    releaseDisplay()
                    mediaProjection = null
                    onProjectionStopped?.invoke()
                }
            },
            mainHandler,
        )
        mediaProjection = projection
    }

    suspend fun captureAndRecognize(
        cropTopPx: Int,
        cropBottomPx: Int,
        region: ReadingRegion? = null,
    ): String = withContext(Dispatchers.Default) {
        val bitmap = captureBitmap()
        try {
            val crop = if (region != null) {
                region.toPixelRect(bitmap.width, bitmap.height)
            } else {
                PixelRect(
                    left = 0,
                    top = cropTopPx.coerceIn(0, bitmap.height - 1),
                    right = bitmap.width,
                    bottom = (bitmap.height - cropBottomPx).coerceIn(1, bitmap.height),
                )
            }
            val cropped = cropBitmap(bitmap, crop)
            try {
                recognize(cropped)
            } finally {
                if (cropped !== bitmap) cropped.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun captureScreenBitmap(
        waitForFreshFrameMs: Long = ScreenCaptureSession.DEFAULT_FRESH_FRAME_WAIT_MS,
    ): Bitmap = captureBitmap(waitForFreshFrameMs)

    /** v68: OCR sub-step timings for the last comic page, in ms. */
    @Volatile
    var lastComicOcrDetail: String = ""
        private set

    private val extraRecognizers = mutableMapOf<ComicOcrScript, TextRecognizer>()

    suspend fun recognizeComicBlocks(
        bitmap: Bitmap,
        crop: PixelRect,
        script: ComicOcrScript,
    ): List<ComicOcrBlock> = withContext(Dispatchers.Default) {
        val tStart = android.os.SystemClock.elapsedRealtime()
        val cropped = OcrBitmapLifetime.derive(bitmap, cropBitmap(bitmap, crop))
        try {
            val offsetX = if (cropped === bitmap) 0 else crop.left.coerceAtLeast(0)
            val offsetY = if (cropped === bitmap) 0 else crop.top.coerceAtLeast(0)
            // v68: OCR a downscaled copy when the long side is large, then map boxes back.
            val longSide = maxOf(cropped.width, cropped.height)
            val scale = if (longSide > OCR_LONG_SIDE_PX) OCR_LONG_SIDE_PX.toFloat() / longSide else 1f
            val ocrInput = if (scale < 1f) {
                OcrBitmapLifetime.derive(
                    cropped,
                    Bitmap.createScaledBitmap(
                        cropped,
                        (cropped.width * scale).toInt().coerceAtLeast(1),
                        (cropped.height * scale).toInt().coerceAtLeast(1),
                        true,
                    ),
                )
            } else {
                cropped
            }
            val tPrepared = android.os.SystemClock.elapsedRealtime()
            // Tiling decision stays based on the original crop size so detection behavior is unchanged.
            val tile = ComicOcrTiles.shouldTile(cropped.width, cropped.height)
            try {
                coroutineScope {
                    var fullMs = 0L
                    var tilesMs = 0L
                    val fullJob = async {
                        val t = android.os.SystemClock.elapsedRealtime()
                        val blocks = recognizeComicLines(ocrInput, script, extra = false)
                        fullMs = android.os.SystemClock.elapsedRealtime() - t
                        blocks
                    }
                    val tilesJob = if (!tile) null else async {
                        val t = android.os.SystemClock.elapsedRealtime()
                        val out = mutableListOf<ComicOcrBlock>()
                        val tiles = ComicOcrTiles.leftRightTiles(ocrInput.width, ocrInput.height)
                        // Left and right tiles run together on the extra recognizer, in parallel with the full pass.
                        val jobs = tiles.mapIndexed { index, tileRect ->
                            async {
                                val tileBitmap = Bitmap.createBitmap(
                                    ocrInput,
                                    tileRect.left.coerceIn(0, ocrInput.width - 1),
                                    tileRect.top.coerceIn(0, ocrInput.height - 1),
                                    tileRect.width.coerceAtLeast(1).coerceAtMost(ocrInput.width - tileRect.left.coerceAtLeast(0)),
                                    tileRect.height.coerceAtLeast(1).coerceAtMost(ocrInput.height - tileRect.top.coerceAtLeast(0)),
                                )
                                OcrBitmapLifetime.derive(ocrInput, tileBitmap)
                                val scaled = if (tileRect.scale != 1f) {
                                    Bitmap.createScaledBitmap(
                                        tileBitmap,
                                        (tileBitmap.width * tileRect.scale).toInt().coerceAtLeast(1),
                                        (tileBitmap.height * tileRect.scale).toInt().coerceAtLeast(1),
                                        true,
                                    )
                                } else {
                                    tileBitmap
                                }
                                OcrBitmapLifetime.derive(tileBitmap, scaled)
                                try {
                                    ensureActive()
                                    recognizeComicLines(scaled, script, extra = true).map { block ->
                                        // Tile boxes are in the (possibly upscaled) tile; map to the OCR input, then to the crop.
                                        val inTile = ComicOcrTiles.mapBoxToCrop(block.bounds, tileRect)
                                        block.copy(bounds = scaleRect(inTile, 1f / scale))
                                    }
                                } finally {
                                    if (scaled !== tileBitmap) OcrBitmapLifetime.recycle(scaled)
                                    if (tileBitmap !== ocrInput) OcrBitmapLifetime.recycle(tileBitmap)
                                }
                            }
                        }
                        jobs.forEach { out += it.await() }
                        tilesMs = android.os.SystemClock.elapsedRealtime() - t
                        out
                    }
                    val fullPass = fullJob.await().map { block ->
                        block.copy(bounds = scaleRect(block.bounds, 1f / scale).offset(offsetX, offsetY))
                    }
                    val tiled = tilesJob?.await()?.map { it.copy(bounds = it.bounds.offset(offsetX, offsetY)) } ?: emptyList()
                    val merged = if (tilesJob == null) fullPass else ComicOcrMerger.merge(fullPass, tiled)
                    lastComicOcrDetail = "input " + cropped.width + "x" + cropped.height +
                        (if (scale < 1f) " -> " + ocrInput.width + "x" + ocrInput.height else "") +
                        ", prepare " + (tPrepared - tStart) + " ms, full pass " + fullMs + " ms" +
                        (if (tile) ", tiles " + tilesMs + " ms (parallel)" else ", no tiles") +
                        ", total " + (android.os.SystemClock.elapsedRealtime() - tStart) + " ms"
                    merged
                }
            } finally {
                if (ocrInput !== cropped) OcrBitmapLifetime.recycle(ocrInput)
            }
        } finally {
            if (cropped !== bitmap) OcrBitmapLifetime.recycle(cropped)
        }
    }

    private fun scaleRect(box: ComicRect, factor: Float): ComicRect {
        if (factor == 1f) return box
        return ComicRect(
            left = (box.left * factor).toInt(),
            top = (box.top * factor).toInt(),
            right = (box.right * factor).toInt(),
            bottom = (box.bottom * factor).toInt(),
        )
    }

    /** v68: loads the configured OCR model ahead of the first comic page. */
    fun warmComicRecognizer(script: ComicOcrScript) {
        runCatching {
            val tiny = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            recognizerFor(script).process(InputImage.fromBitmap(tiny, 0))
                .addOnCompleteListener(java.util.concurrent.Executor { it.run() }) { runCatching { tiny.recycle() } }
            val extraTiny = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            extraRecognizerFor(script).process(InputImage.fromBitmap(extraTiny, 0))
                .addOnCompleteListener(java.util.concurrent.Executor { it.run() }) { runCatching { extraTiny.recycle() } }
        }
    }

    private suspend fun recognizeComicLines(
        bitmap: Bitmap,
        script: ComicOcrScript,
        extra: Boolean = false,
    ): List<ComicOcrBlock> {
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = suspendCancellableCoroutine { cont ->
            val lease = OcrBitmapLifetime.begin(bitmap)
            try {
                (if (extra) extraRecognizerFor(script) else recognizerFor(script)).process(image)
                    .addOnSuccessListener { text -> if (cont.isActive) cont.resume(text) }
                    .addOnFailureListener { error -> if (cont.isActive) cont.resumeWithException(error) }
                    .addOnCompleteListener(java.util.concurrent.Executor { it.run() }) { OcrBitmapLifetime.end(lease) }
            } catch (error: Exception) {
                OcrBitmapLifetime.end(lease)
                throw error
            }
        }
        return result.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                val bounds = ComicRect(
                    left = box.left,
                    top = box.top,
                    right = box.right,
                    bottom = box.bottom,
                )
                ComicOcrBlock(
                    text = line.text,
                    bounds = bounds,
                    angleDegrees = ComicTextOrientation.resolvedAngle(
                        text = line.text,
                        bounds = bounds,
                        angleDegrees = lineAngle(line),
                    ),
                )
            }
        }
    }

    private fun lineAngle(line: com.google.mlkit.vision.text.Text.Line): Float {
        val reported = ComicTextOrientation.normalizeAngle(line.angle)
        if (kotlin.math.abs(reported) >= 1f) return reported
        val corners = line.cornerPoints
        if (corners != null && corners.size >= 2) {
            val dx = (corners[1].x - corners[0].x).toFloat()
            val dy = (corners[1].y - corners[0].y).toFloat()
            if (dx != 0f || dy != 0f) {
                val derived = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat()
                val normalized = ComicTextOrientation.normalizeAngle(derived)
                if (kotlin.math.abs(normalized) >= 8f) return normalized
            }
        }
        return reported
    }

    companion object {
        /** v68: OCR input is downscaled so its long side is at most this many pixels. */
        const val OCR_LONG_SIDE_PX = 2000
    }

    fun stopProjection() {
        releaseDisplay()
        mediaProjection?.stop()
        mediaProjection = null
        scriptRecognizers.values.forEach { runCatching { it.close() } }
        scriptRecognizers.clear()
        synchronized(extraRecognizers) {
            extraRecognizers.values.forEach { runCatching { it.close() } }
            extraRecognizers.clear()
        }
    }

    private fun newRecognizer(script: ComicOcrScript): TextRecognizer = when (script) {
        ComicOcrScript.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        ComicOcrScript.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        ComicOcrScript.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        ComicOcrScript.LATIN, ComicOcrScript.AUTO -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private fun extraRecognizerFor(script: ComicOcrScript): TextRecognizer = synchronized(extraRecognizers) {
        extraRecognizers.getOrPut(script) { newRecognizer(script) }
    }

    private fun recognizerFor(script: ComicOcrScript): TextRecognizer {
        if (script == ComicOcrScript.LATIN || script == ComicOcrScript.AUTO) return recognizer
        return scriptRecognizers.getOrPut(script) {
            when (script) {
                ComicOcrScript.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
                ComicOcrScript.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                ComicOcrScript.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
                ComicOcrScript.LATIN, ComicOcrScript.AUTO -> recognizer
            }
        }
    }

    private suspend fun captureBitmap(
        waitForFreshFrameMs: Long = ScreenCaptureSession.DEFAULT_FRESH_FRAME_WAIT_MS,
    ): Bitmap = captureMutex.withLock {
        val projection = mediaProjection
            ?: throw IllegalStateException("Screen capture is not ready. Grant Screen Capture permission first.")
        val metrics = displayMetrics()
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val density = metrics.densityDpi
        ensureDisplay(projection, width, height, density)

        val startSequence = synchronized(frameLock) { frameSequence }
        val startedAt = System.currentTimeMillis()
        while (true) {
            val snapshot = synchronized(frameLock) {
                FrameSnapshot(
                    sequence = frameSequence,
                    hasFrame = latestFrame != null && latestFrame?.isRecycled == false,
                    matchesDisplay = latestFrame?.width == width && latestFrame?.height == height,
                )
            }
            when (
                ScreenCaptureSession.frameDecision(
                    startSequence = startSequence,
                    currentSequence = snapshot.sequence,
                    waitedMs = System.currentTimeMillis() - startedAt,
                    freshWaitMs = waitForFreshFrameMs.coerceAtLeast(0L),
                    hasCachedFrame = snapshot.hasFrame,
                    cachedMatchesDisplay = snapshot.matchesDisplay,
                )
            ) {
                CaptureFrameDecision.FRESH, CaptureFrameDecision.CACHED -> {
                    return@withLock copyLatestFrame()
                        ?: throw IllegalStateException("Screen capture frame was unavailable.")
                }
                CaptureFrameDecision.WAIT -> delay(16)
                CaptureFrameDecision.MISSING -> {
                    throw IllegalStateException("Screen capture did not produce a frame.")
                }
            }
        }
        error("Screen capture loop ended unexpectedly.")
    }

    private fun ensureDisplay(
        projection: MediaProjection,
        width: Int,
        height: Int,
        density: Int,
    ) {
        when (
            ScreenCaptureSession.displayAction(
                displayCreated = virtualDisplay != null && imageReader != null,
                currentWidth = displayWidth,
                currentHeight = displayHeight,
                currentDensity = displayDensity,
                nextWidth = width,
                nextHeight = height,
                nextDensity = density,
            )
        ) {
            CaptureDisplayAction.CREATE -> {
                val reader = newReader(width, height)
                imageReader = reader
                virtualDisplay = projection.createVirtualDisplay(
                    "grok-book-reader",
                    width,
                    height,
                    density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    mainHandler,
                )
                displayWidth = width
                displayHeight = height
                displayDensity = density
            }
            CaptureDisplayAction.REUSE -> Unit
            CaptureDisplayAction.RESIZE -> {
                val display = virtualDisplay ?: return
                display.setSurface(null)
                imageReader?.setOnImageAvailableListener(null, null)
                imageReader?.close()
                clearCachedFrame()
                val reader = newReader(width, height)
                imageReader = reader
                display.resize(width, height, density)
                display.setSurface(reader.surface)
                displayWidth = width
                displayHeight = height
                displayDensity = density
            }
        }
    }

    private fun newReader(width: Int, height: Int): ImageReader {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ available ->
            val image = available.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val bitmap = image.toBitmap()
                synchronized(frameLock) {
                    latestFrame?.takeIf { !it.isRecycled }?.recycle()
                    latestFrame = bitmap
                    frameSequence += 1
                }
            } catch (_: Exception) {
                // Drop a bad frame and keep the previous cached copy.
            } finally {
                image.close()
            }
        }, mainHandler)
        return reader
    }

    private fun copyLatestFrame(): Bitmap? = synchronized(frameLock) {
        val frame = latestFrame ?: return null
        if (frame.isRecycled) return null
        frame.copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun clearCachedFrame() {
        synchronized(frameLock) {
            latestFrame?.takeIf { !it.isRecycled }?.recycle()
            latestFrame = null
        }
    }

    private data class FrameSnapshot(
        val sequence: Long,
        val hasFrame: Boolean,
        val matchesDisplay: Boolean,
    )

    private suspend fun recognize(bitmap: Bitmap): String {
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { text -> if (cont.isActive) cont.resume(text) }
                .addOnFailureListener { error -> if (cont.isActive) cont.resumeWithException(error) }
        }
        val lines = result.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                OcrLine(
                    text = line.text,
                    left = box.left,
                    top = box.top,
                    right = box.right,
                    bottom = box.bottom,
                )
            }
        }
        return OcrParagraphAssembler.assemble(
            lines = lines,
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            cropTopPx = 0,
            cropBottomPx = 0,
        )
    }

    private fun cropBitmap(bitmap: Bitmap, crop: PixelRect): Bitmap {
        val left = crop.left.coerceIn(0, bitmap.width - 1)
        val top = crop.top.coerceIn(0, bitmap.height - 1)
        val right = crop.right.coerceIn(left + 1, bitmap.width)
        val bottom = crop.bottom.coerceIn(top + 1, bitmap.height)
        if (left == 0 && top == 0 && right == bitmap.width && bottom == bitmap.height) return bitmap
        return Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
    }

    private fun displayMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics
    }

    private fun releaseDisplay() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null
        displayWidth = 0
        displayHeight = 0
        displayDensity = 0
        clearCachedFrame()
    }

    private fun Image.toBitmap(): Bitmap {
        val plane = planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val bitmap = Bitmap.createBitmap(
            width + rowPadding / pixelStride,
            height,
            Bitmap.Config.ARGB_8888,
        )
        bitmap.copyPixelsFromBuffer(buffer)
        return if (bitmap.width == width) {
            bitmap
        } else {
            val cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height)
            bitmap.recycle()
            cropped
        }
    }
}
