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

object GifGenerator {

    /**
     * 1 コマの長さ。GIF は 1/100 秒単位なので 40ms = 4/100 秒（= 25 コマ/秒）で誤差なし。
     * （以前は 60ms = 約 17 コマ/秒。もっと滑らかにしたければ 30 や 20 にする。
     *   小さくするほどコマ数が増えて、ファイルも大きくなる）
     */
    private const val FRAME_DELAY_MS = 40

    /** 最大コマ数（40ms × 750 = 30 秒） */
    private const val MAX_FRAMES = 750

    /** 1 コマ分の作業用メモリ（描画先 Bitmap と画素配列）。使い回してメモリ確保を減らす */
    private class Work(val bitmap: Bitmap, val pixels: IntArray)

    suspend fun generateGif(
        context: Context,
        strokes: List<LiveStroke>,
        background: BackgroundOption,
        aspectRatio: CanvasAspectRatio,
        fadeOut: Boolean = false,
        canvasRatio: Float? = null,   // 写真・動画の背景のとき：そのサイズの縦横比（null なら aspectRatio を使う）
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

            // 出力サイズ（長辺 400px 前後）
            val (targetW, targetH) = if (canvasRatio != null) {
                // 背景の写真・動画と同じ縦横比（長辺 480px）
                if (canvasRatio >= 1f) 480 to (480f / canvasRatio).toInt().coerceAtLeast(16)
                else (480f * canvasRatio).toInt().coerceAtLeast(16) to 480
            } else when (aspectRatio) {
                CanvasAspectRatio.SQUARE_1_1 -> 400 to 400
                CanvasAspectRatio.PORTRAIT_9_16 -> 288 to 512
                CanvasAspectRatio.LANDSCAPE_16_9 -> 512 to 288
                CanvasAspectRatio.STANDARD_4_3 -> 440 to 330
            }

            // タイミング：プレビューと同じ（録画した実時間 + エフェクトの余韻）
            val totalDuration = strokes.totalDurationMs(fadeOut, background.minTotalMs())
            val frameCount = ((totalDuration + FRAME_DELAY_MS - 1) / FRAME_DELAY_MS).toInt().coerceIn(12, MAX_FRAMES)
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
            encoder.setDelay(FRAME_DELAY_MS)
            encoder.setRepeat(0) // Infinite loop
            encoder.start(stream)
            encoder.begin(targetW, targetH)

            // 並列に処理するスレッド（描画と差分エンコードをそれぞれ複数スレッドで同時に進める）
            val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 6)
            val exec = Executors.newFixedThreadPool(threads)
            executor = exec
            val dispatcher = exec.asCoroutineDispatcher()
            val maxInFlight = threads * 2
            val pool = ConcurrentLinkedQueue<Work>()
            val deltaTracker = GifDeltaTracker(targetW, targetH)

            class EncodeJob(val deferred: Deferred<EncodedFrame>, var delayMs: Int)

            coroutineScope {
                val renderInFlight = ArrayDeque<Deferred<Work>>()
                val encodeInFlight = ArrayDeque<EncodeJob>()
                var processed = 0
                var written = 0

                suspend fun flushOldestEncode() {
                    val job = encodeInFlight.removeFirst()
                    val encoded = job.deferred.await()
                    encoder.writeEncodedFrame(encoded, job.delayMs)
                    written++
                    onProgress(((processed + written).toFloat() / (frameCount * 2f)).coerceIn(0f, 1f))
                }

                suspend fun consumeOldestRender() {
                    val work = renderInFlight.removeFirst().await()
                    val delta = try {
                        deltaTracker.nextDelta(work.pixels)
                    } finally {
                        pool.offer(work)
                    }
                    processed++
                    if (delta == null) {
                        if (encodeInFlight.isNotEmpty()) {
                            encodeInFlight.last().delayMs += FRAME_DELAY_MS
                        } else {
                            encoder.addDuplicateDelay(FRAME_DELAY_MS)
                        }
                        written++
                        onProgress(((processed + written).toFloat() / (frameCount * 2f)).coerceIn(0f, 1f))
                    } else {
                        encodeInFlight.addLast(
                            EncodeJob(
                                deferred = async(dispatcher) { GifEncoder.encodeDeltaFrame(delta) },
                                delayMs = FRAME_DELAY_MS
                            )
                        )
                        while (encodeInFlight.size >= maxInFlight) flushOldestEncode()
                    }
                }

                for (frameIdx in 0 until frameCount) {
                    ensureActive()
                    val currentAnimTime = frameIdx * FRAME_DELAY_MS.toLong()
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
                while (encodeInFlight.isNotEmpty()) flushOldestEncode()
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
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/LiveMessage")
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