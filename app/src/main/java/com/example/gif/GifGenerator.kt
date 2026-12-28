package com.example.gif

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.drawing.StrokeRenderer
import com.example.model.BackgroundOption
import com.example.model.CanvasAspectRatio
import com.example.model.LiveStroke
import com.example.model.minTotalMs
import com.example.model.recordedDurationMs
import com.example.model.totalDurationMs
import com.example.video.BackgroundMediaHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

object GifGenerator {

    /** 1 コマ分の作業用メモリ（描画先 Bitmap と画素配列）。使い回してメモリ確保を減らす */
    private class Work(val bitmap: Bitmap, val pixels: IntArray)

    private fun evenPx(value: Float): Int = ((value / 2f).roundToInt() * 2).coerceAtLeast(16)

    suspend fun generateGif(
        context: Context,
        strokes: List<LiveStroke>,
        background: BackgroundOption,
        aspectRatio: CanvasAspectRatio,
        fadeOut: Boolean = false,
        canvasRatio: Float? = null,   // 写真・動画の背景のとき：そのサイズの縦横比（null なら aspectRatio を使う）
        quality: GifQuality = GifQuality.BALANCED,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        var videoReader: BackgroundMediaHelper.VideoFrameReader? = null
        var executor: ExecutorService? = null
        var outputFile: File? = null
        var outputStream: BufferedOutputStream? = null
        try {
            if (strokes.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("No strokes were drawn"))
            }

            val baseDelayMs = quality.frameDelayMs
            val maxFrames = quality.maxFrames
            val encodeOptions = GifEncodeOptions.fromQuality(quality)

            // 出力サイズ（画質プリセットに応じて解像度を調整）
            val (targetW, targetH) = if (canvasRatio != null) {
                val longSide = quality.maxLongSidePhoto.toFloat()
                if (canvasRatio >= 1f) evenPx(longSide) to evenPx(longSide / canvasRatio)
                else evenPx(longSide * canvasRatio) to evenPx(longSide)
            } else {
                val scale = quality.presetScale
                when (aspectRatio) {
                    CanvasAspectRatio.SQUARE_1_1 -> evenPx(400f * scale) to evenPx(400f * scale)
                    CanvasAspectRatio.PORTRAIT_9_16 -> evenPx(288f * scale) to evenPx(512f * scale)
                    CanvasAspectRatio.LANDSCAPE_16_9 -> evenPx(512f * scale) to evenPx(288f * scale)
                    CanvasAspectRatio.STANDARD_4_3 -> evenPx(440f * scale) to evenPx(330f * scale)
                }
            }

            // タイミング：プレビューと同じ（録画した実時間 + エフェクトの余韻）
            val totalDuration = strokes.totalDurationMs(fadeOut, background.minTotalMs())
            val frameCount = ((totalDuration + baseDelayMs - 1) / baseDelayMs).toInt().coerceIn(12, maxFrames)
            val recordedMs = strokes.recordedDurationMs()

            // 背景の準備
            var photoBitmap: Bitmap? = null
            var presetBitmap: Bitmap? = null
            var videoClipStartMs = 0L
            var videoClipLengthMs = 1000L

            when (background) {
                is BackgroundOption.UserPhoto -> {
                    photoBitmap = BackgroundMediaHelper.loadPhotoBitmap(
                        context,
                        Uri.parse(background.uriString),
                        targetW,
                        targetH
                    )
                }
                is BackgroundOption.PresetDrawable -> {
                    presetBitmap = BitmapFactory.decodeResource(context.resources, background.resId)
                }
                is BackgroundOption.UserVideo -> {
                    videoReader = BackgroundMediaHelper.VideoFrameReader(context, Uri.parse(background.uriString))
                    videoClipStartMs = background.clipStartMs
                    videoClipLengthMs = background.effectiveClipLengthMs
                }
                else -> Unit
            }
            val solidColor = if (background is BackgroundOption.Solid) background.colorInt else null
            val gradientColors = if (background is BackgroundOption.Gradient) background.colorsInt else null
            val reader = videoReader

            // 出力ファイル
            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val outputDir = File(context.cacheDir, "live_messages").apply { mkdirs() }
            val file = File(outputDir, "LIVE_MSG_$timeStamp.gif")
            outputFile = file
            val stream = BufferedOutputStream(FileOutputStream(file), 64 * 1024)
            outputStream = stream

            val encoder = GifEncoder()
            encoder.setDelay(baseDelayMs)
            encoder.setRepeat(0) // Infinite loop
            encoder.start(stream)

            // 並列描画スレッド（描画を並列化し、量子化フィードバック付き差分エンコードは順序通りに実行）
            val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 6)
            val exec = Executors.newFixedThreadPool(threads)
            executor = exec
            val dispatcher = exec.asCoroutineDispatcher()
            val maxInFlight = threads * 2
            val pool = ConcurrentLinkedQueue<Work>()
            val deltaTracker = GifDeltaTracker(targetW, targetH, quality.noiseThreshold)

            var globalPalette: IntArray? = null
            var headerInitialized = false
            var hasEmittedFirstFrame = false
            var lastEmittedDelayMs = 0

            coroutineScope {
                val renderInFlight = ArrayDeque<Deferred<Work>>()
                var processed = 0

                suspend fun consumeOldestRender() {
                    val work = renderInFlight.removeFirst().await()
                    try {
                        val delta = deltaTracker.nextDeltaForFeedback(work.pixels)
                        if (delta == null) {
                            // 完全一致またはノイズしきい値以下：直前フレームの表示時間を延ばすだけ
                            encoder.addDuplicateDelay(baseDelayMs)
                            lastEmittedDelayMs += baseDelayMs
                        } else if (
                            hasEmittedFirstFrame &&
                            quality.adaptiveQuietRatio > 0f &&
                            delta.changedRatio <= quality.adaptiveQuietRatio &&
                            lastEmittedDelayMs + baseDelayMs <= quality.adaptiveMaxDelayMs
                        ) {
                            // 可変フレーム間隔：極小変化コマは間隔をまとめて容量を抑える
                            encoder.addDuplicateDelay(baseDelayMs)
                            lastEmittedDelayMs += baseDelayMs
                        } else {
                            if (!headerInitialized) {
                                globalPalette = if (quality.allowGlobalPalette) {
                                    GifEncoder.buildGlobalPalette(delta.pixels, minOf(quality.maxColors, 255))
                                } else {
                                    null
                                }
                                encoder.begin(targetW, targetH, globalPalette)
                                headerInitialized = true
                            }
                            val encoded = GifEncoder.encodeDeltaFrameWithFeedback(
                                delta = delta,
                                options = encodeOptions,
                                fixedPalette = globalPalette,
                                recordQuantizedPixels = true
                            )
                            deltaTracker.commitQuantized(delta, work.pixels, encoded.quantizedPixels)
                            encoder.writeEncodedFrame(encoded.frame, baseDelayMs)
                            hasEmittedFirstFrame = true
                            lastEmittedDelayMs = baseDelayMs
                        }
                    } finally {
                        pool.offer(work)
                    }
                    processed++
                    onProgress((processed.toFloat() / frameCount.toFloat()).coerceIn(0f, 1f))
                }

                for (frameIdx in 0 until frameCount) {
                    ensureActive()
                    val currentAnimTime = frameIdx * baseDelayMs.toLong()
                    val currentCutoffTime = minOf(currentAnimTime, recordedMs)

                    // 背景（動画は 1 コマずつ順番に読む必要があるので、ここ＝1 本のスレッドで読む）
                    val frameBgBitmap: Bitmap? = when {
                        reader != null -> reader.frameAt(
                            videoClipStartMs + currentAnimTime.coerceAtMost(videoClipLengthMs - 1L),
                            targetW,
                            targetH
                        )
                        photoBitmap != null -> photoBitmap
                        presetBitmap != null -> presetBitmap
                        else -> null
                    }
                    val recycleBg = reader != null

                    renderInFlight.addLast(async(dispatcher) {
                        val work = pool.poll() ?: Work(
                            Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888),
                            IntArray(targetW * targetH)
                        )
                        var handedOff = false
                        try {
                            StrokeRenderer.renderFrame(
                                bitmap = work.bitmap,
                                strokes = strokes,
                                cutoffTimeMs = currentCutoffTime,
                                animationTimeMs = currentAnimTime,
                                bgBitmap = frameBgBitmap,
                                bgSolidColor = solidColor,
                                bgGradient = gradientColors,
                                fadeOut = fadeOut
                            )
                            work.bitmap.getPixels(work.pixels, 0, targetW, 0, 0, targetW, targetH)
                            handedOff = true
                            work
                        } finally {
                            if (recycleBg) frameBgBitmap?.recycle()
                            if (!handedOff) pool.offer(work)
                        }
                    })

                    while (renderInFlight.size >= maxInFlight) consumeOldestRender()
                }
                while (renderInFlight.isNotEmpty()) consumeOldestRender()
            }

            if (!headerInitialized) {
                encoder.begin(targetW, targetH, null)
            }
            encoder.finish()
            stream.close()
            outputStream = null

            Result.success(file)
        } catch (e: CancellationException) {
            try { outputStream?.close() } catch (_: Exception) { }
            outputFile?.delete()
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            try { outputStream?.close() } catch (_: Exception) { }
            outputFile?.delete()
            Result.failure(e)
        } finally {
            videoReader?.close()
            executor?.shutdownNow()
        }
    }

    /**
     * Gets shareable Uri using FileProvider.
     */
    fun getShareableUri(context: Context, file: File): Uri {
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    /**
     * Copies GIF to standard MediaStore Pictures collection.
     */
    suspend fun saveToGallery(context: Context, file: File): Uri? = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val contentValues = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/InkMotion")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { inp ->
                        inp.copyTo(out)
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentValues.clear()
                    contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, contentValues, null, null)
                }
            }
            uri
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}