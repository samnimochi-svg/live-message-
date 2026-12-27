package com.example.video

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.drawing.StrokeRenderer
import com.example.model.BackgroundOption
import com.example.model.CanvasAspectRatio
import com.example.model.LiveStroke
import com.example.model.minTotalMs
import com.example.model.recordedDurationMs
import com.example.model.totalDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** 書き出し形式 */
enum class ExportFormat(val label: String, val extension: String, val mime: String) {
    GIF("GIF", "gif", "image/gif"),
    MP4("MP4", "mp4", "video/mp4")
}

/**
 * MP4 (H.264) 書き出し。
 * GIF と同じ StrokeRenderer で 1 フレームずつ描き、MediaCodec でエンコードして MediaMuxer で保存する。
 * GIF よりも高解像度・高フレームレート（30fps）で、色も綺麗に出る。
 */
object Mp4Generator {

    private const val FPS = 30
    private const val MAX_FRAMES = FPS * 30 // 最大 30 秒

    suspend fun generateMp4(
        context: Context,
        strokes: List<LiveStroke>,
        background: BackgroundOption,
        aspectRatio: CanvasAspectRatio,
        fadeOut: Boolean = false,
        canvasRatio: Float? = null,   // 写真・動画の背景のとき：そのサイズの縦横比（null なら aspectRatio を使う）
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var outputFile: File? = null
        var videoReader: BackgroundMediaHelper.VideoFrameReader? = null
        var executor: ExecutorService? = null
        try {
            if (strokes.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("No strokes were drawn"))
            }

            // エンコーダが扱いやすい 16 の倍数サイズ
            val (w, h) = if (canvasRatio != null) {
                // 背景の写真・動画と同じ縦横比（長辺 1280px、短辺は 16 の倍数に丸める）
                fun short16(longSide: Int, r: Float): Int =
                    (Math.round(longSide * r / 16f) * 16).coerceAtLeast(16)
                if (canvasRatio >= 1f) 1280 to short16(1280, 1f / canvasRatio)
                else short16(1280, canvasRatio) to 1280
            } else when (aspectRatio) {
                CanvasAspectRatio.SQUARE_1_1 -> 960 to 960
                CanvasAspectRatio.PORTRAIT_9_16 -> 720 to 1280
                CanvasAspectRatio.LANDSCAPE_16_9 -> 1280 to 720
                CanvasAspectRatio.STANDARD_4_3 -> 960 to 720
            }

            val totalMs = strokes.totalDurationMs(fadeOut, background.minTotalMs())
            val recordedMs = strokes.recordedDurationMs()
            val frameCount = ((totalMs * FPS + 999L) / 1000L).toInt().coerceIn(FPS / 2, MAX_FRAMES)

            // 背景の準備（GIF と同じ）
            var photoBitmap: Bitmap? = null
            var presetBitmap: Bitmap? = null
            var videoClipStartMs = 0L
            var videoClipLengthMs = 1000L
            when (background) {
                is BackgroundOption.UserPhoto ->
                    photoBitmap = BackgroundMediaHelper.loadPhotoBitmap(context, Uri.parse(background.uriString), w, h)
                is BackgroundOption.PresetDrawable ->
                    presetBitmap = BitmapFactory.decodeResource(context.resources, background.resId)
                is BackgroundOption.UserVideo -> {
                    videoReader = BackgroundMediaHelper.VideoFrameReader(context, Uri.parse(background.uriString))
                    videoClipStartMs = background.clipStartMs
                    videoClipLengthMs = background.effectiveClipLengthMs
                }
                else -> Unit
            }
            val solidColor = if (background is BackgroundOption.Solid) background.colorInt else null
            val gradientColors = if (background is BackgroundOption.Gradient) background.colorsInt else null

            // 出力先
            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val outputDir = File(context.cacheDir, "live_messages").apply { mkdirs() }
            val file = File(outputDir, "LIVE_MSG_$timeStamp.mp4")
            outputFile = file

            // エンコーダ設定
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, (w * h * FPS * 0.18).toInt().coerceIn(2_000_000, 12_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = enc
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            val mux = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            var trackIndex = -1
            val info = MediaCodec.BufferInfo()

            // 出力側（エンコード済みデータ）を取り出して muxer へ書く
            fun drain(endOfStream: Boolean) {
                var spins = 0
                while (true) {
                    val idx = enc.dequeueOutputBuffer(info, if (endOfStream) 10_000L else 0L)
                    when {
                        idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) return
                            if (++spins > 500) return // 念のための打ち切り
                        }
                        idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            trackIndex = mux.addTrack(enc.outputFormat)
                            mux.start()
                            muxerStarted = true
                        }
                        idx >= 0 -> {
                            val buf = enc.getOutputBuffer(idx)
                            if (buf != null && info.size > 0 &&
                                (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted
                            ) {
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                mux.writeSampleData(trackIndex, buf, info)
                            }
                            enc.releaseOutputBuffer(idx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                        }
                    }
                }
            }

            // 並列に処理するスレッド（描画 → YUV 変換 を、コマごとに別スレッドで同時に進める。
            // エンコーダへの受け渡しは順番どおりに 1 本で行う）
            val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 6)
            val exec = Executors.newFixedThreadPool(threads)
            executor = exec
            val dispatcher = exec.asCoroutineDispatcher()
            val maxInFlight = threads * 2
            val pool = ConcurrentLinkedQueue<Work>()
            val reader = videoReader

            // 1 コマ分を MediaCodec の入力へ渡す
            fun feed(index: Int, frame: YuvFrame) {
                var inIdx = enc.dequeueInputBuffer(10_000L)
                while (inIdx < 0) {
                    drain(false)
                    inIdx = enc.dequeueInputBuffer(10_000L)
                }
                val image = enc.getInputImage(inIdx)
                    ?: throw IllegalStateException("This device's encoder did not accept the input image")
                writeYuv(image, frame, w, h)
                val ptsUs = index * 1_000_000L / FPS
                enc.queueInputBuffer(inIdx, 0, w * h * 3 / 2, ptsUs, 0)
                drain(false)
                onProgress((index + 1).toFloat() / frameCount)
            }

            coroutineScope {
                val inFlight = ArrayDeque<Deferred<YuvFrame>>()
                var fed = 0

                for (i in 0 until frameCount) {
                    ensureActive()
                    val animMs = i * 1000L / FPS
                    val cutoffMs = minOf(animMs, recordedMs)

                    // 背景（動画は順番に読む必要があるので、ここ＝1 本のスレッドで読む）
                    val bg: Bitmap? = when {
                        // 選んだ範囲の中の、この時刻のフレーム（範囲の終わりを過ぎたら最後のフレームで止める）
                        reader != null -> reader.frameAt(
                            videoClipStartMs + animMs.coerceAtMost(videoClipLengthMs - 1L), w, h
                        )
                        photoBitmap != null -> photoBitmap
                        presetBitmap != null -> presetBitmap
                        else -> null
                    }
                    val recycleBg = reader != null

                    inFlight.addLast(async(dispatcher) {
                        val work = pool.poll() ?: Work(
                            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888),
                            IntArray(w * h)
                        )
                        try {
                            StrokeRenderer.renderFrame(
                                bitmap = work.bitmap,
                                strokes = strokes,
                                cutoffTimeMs = cutoffMs,
                                animationTimeMs = animMs,
                                bgBitmap = bg,
                                bgSolidColor = solidColor,
                                bgGradient = gradientColors,
                                fadeOut = fadeOut
                            )
                            work.bitmap.getPixels(work.pixels, 0, w, 0, 0, w, h)
                            toYuv(work.pixels, w, h)
                        } finally {
                            if (recycleBg) bg?.recycle()
                            pool.offer(work)
                        }
                    })

                    while (inFlight.size >= maxInFlight) {
                        feed(fed, inFlight.removeFirst().await())
                        fed++
                    }
                }
                while (inFlight.isNotEmpty()) {
                    feed(fed, inFlight.removeFirst().await())
                    fed++
                }
            }

            // 終了合図
            var eosIdx = enc.dequeueInputBuffer(10_000L)
            while (eosIdx < 0) {
                drain(false)
                eosIdx = enc.dequeueInputBuffer(10_000L)
            }
            enc.queueInputBuffer(eosIdx, 0, 0, frameCount * 1_000_000L / FPS, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)

            Result.success(file)
        } catch (e: CancellationException) {
            outputFile?.delete()
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            outputFile?.delete()
            Result.failure(e)
        } finally {
            executor?.shutdownNow()
            videoReader?.close()
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            try { if (muxerStarted) muxer?.stop() } catch (_: Exception) { }
            try { muxer?.release() } catch (_: Exception) { }
        }
    }

    /** 1 コマ分の YUV420（平面ごとの配列）。どのスレッドでも作れる */
    private class YuvFrame(val y: ByteArray, val u: ByteArray, val v: ByteArray)

    /** 描画用の作業メモリ（Bitmap と画素配列）。使い回してメモリ確保を減らす */
    private class Work(val bitmap: Bitmap, val pixels: IntArray)

    /** ARGB → YUV420（BT.601 / 制限レンジ）。色は 2×2 画素の平均。w, h は偶数 */
    private fun toYuv(pixels: IntArray, w: Int, h: Int): YuvFrame {
        val cw = w / 2
        val ch = h / 2
        val y = ByteArray(w * h)
        val u = ByteArray(cw * ch)
        val v = ByteArray(cw * ch)

        for (j in 0 until h) {
            val rowOff = j * w
            for (i in 0 until w) {
                val c = pixels[rowOff + i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val yy = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                y[rowOff + i] = (if (yy > 255) 255 else yy).toByte()
            }
        }
        for (cj in 0 until ch) {
            val r0 = (cj * 2) * w
            val r1 = r0 + w
            for (ci in 0 until cw) {
                val i0 = r0 + ci * 2
                val i1 = r1 + ci * 2
                val p0 = pixels[i0]; val p1 = pixels[i0 + 1]
                val p2 = pixels[i1]; val p3 = pixels[i1 + 1]
                val r = (((p0 shr 16) and 0xFF) + ((p1 shr 16) and 0xFF) + ((p2 shr 16) and 0xFF) + ((p3 shr 16) and 0xFF)) shr 2
                val g = (((p0 shr 8) and 0xFF) + ((p1 shr 8) and 0xFF) + ((p2 shr 8) and 0xFF) + ((p3 shr 8) and 0xFF)) shr 2
                val b = ((p0 and 0xFF) + (p1 and 0xFF) + (p2 and 0xFF) + (p3 and 0xFF)) shr 2
                val uu = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val vv = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                u[cj * cw + ci] = uu.coerceIn(0, 255).toByte()
                v[cj * cw + ci] = vv.coerceIn(0, 255).toByte()
            }
        }
        return YuvFrame(y, u, v)
    }

    /** YUV 配列を、エンコーダの入力 Image（ストライドはエンコーダ側の都合）へ書き込む */
    private fun writeYuv(image: Image, f: YuvFrame, w: Int, h: Int) {
        val cw = w / 2
        val ch = h / 2
        writePlane(image.planes[0], f.y, w, h)
        writePlane(image.planes[1], f.u, cw, ch)
        writePlane(image.planes[2], f.v, cw, ch)
    }

    private fun writePlane(plane: Image.Plane, src: ByteArray, pw: Int, ph: Int) {
        val buf = plane.buffer
        val row = plane.rowStride
        val pix = plane.pixelStride
        if (pix == 1) {
            // 1 行ずつまとめて書く（速い）
            if (row == pw) {
                buf.position(0)
                buf.put(src, 0, pw * ph)
            } else {
                for (j in 0 until ph) {
                    buf.position(j * row)
                    buf.put(src, j * pw, pw)
                }
            }
        } else {
            // U と V が交互に並ぶ形式（NV12 / NV21）：1 つずつ書く
            for (j in 0 until ph) {
                val base = j * row
                val s = j * pw
                for (i in 0 until pw) {
                    buf.put(base + i * pix, src[s + i])
                }
            }
        }
    }

    /** 端末の「ムービー」フォルダ（Movies/LiveMessage）へコピー */
    suspend fun saveToGallery(context: Context, file: File): Uri? = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/LiveMessage")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
            }
            uri
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}