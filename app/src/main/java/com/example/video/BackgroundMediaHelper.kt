package com.example.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.media.ExifInterface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object BackgroundMediaHelper {

    suspend fun loadPhotoBitmap(context: Context, uri: Uri, targetWidth: Int = 720, targetHeight: Int = 1280): Bitmap? {
        return withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    // First decode bounds
                    val options = BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    BitmapFactory.decodeStream(stream, null, options)

                    val srcW = options.outWidth
                    val srcH = options.outHeight
                    var inSampleSize = 1
                    if (srcW > targetWidth || srcH > targetHeight) {
                        val halfH = srcH / 2
                        val halfW = srcW / 2
                        while ((halfH / inSampleSize) >= targetHeight && (halfW / inSampleSize) >= targetWidth) {
                            inSampleSize *= 2
                        }
                    }

                    // Decode real bitmap with sample size
                    val decoded = context.contentResolver.openInputStream(uri)?.use { stream2 ->
                        val decodeOptions = BitmapFactory.Options().apply {
                            this.inSampleSize = inSampleSize
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                        BitmapFactory.decodeStream(stream2, null, decodeOptions)
                    }
                    // スマホの写真は向きが EXIF に入っているので、見た目どおりの向きに直す
                    if (decoded == null) null else rotateByExif(context, uri, decoded)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }
    }

    /** EXIF の向き情報どおりに回転した画像を返す（回転不要ならそのまま） */
    private fun rotateByExif(context: Context, uri: Uri, src: Bitmap): Bitmap {
        val degrees = exifDegrees(context, uri)
        if (degrees == 0) return src
        return try {
            val m = Matrix().apply { postRotate(degrees.toFloat()) }
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        } catch (e: Exception) {
            src
        }
    }

    private fun exifDegrees(context: Context, uri: Uri): Int {
        return try {
            context.contentResolver.openInputStream(uri)?.use { s ->
                when (ExifInterface(s).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (e: Exception) {
            0
        }
    }

    /** 写真の「見た目どおりの」幅×高さ（向き補正済み）。読めなければ null */
    suspend fun getPhotoSize(context: Context, uri: Uri): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            val w = opts.outWidth
            val h = opts.outHeight
            if (w <= 0 || h <= 0) return@withContext null
            val deg = exifDegrees(context, uri)
            if (deg == 90 || deg == 270) h to w else w to h
        } catch (e: Exception) {
            null
        }
    }

    /** 動画の「見た目どおりの」幅×高さ（回転補正済み）。読めなければ null */
    suspend fun getVideoSize(context: Context, uri: Uri): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (w <= 0 || h <= 0) return@withContext null
            if (rot == 90 || rot == 270) h to w else w to h
        } catch (e: Exception) {
            null
        } finally {
            try { retriever.release() } catch (e: Exception) { /* ignore */ }
        }
    }

    suspend fun getVideoDurationMs(context: Context, uri: Uri): Long {
        return withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                durationStr?.toLongOrNull() ?: 3000L
            } catch (e: Exception) {
                3000L
            } finally {
                try {
                    retriever.release()
                } catch (e: Exception) {
                    // Ignore
                }
            }
        }
    }

    suspend fun extractVideoFrame(
        context: Context,
        uri: Uri,
        timeMs: Long,
        targetWidth: Int = 480,
        targetHeight: Int = 480
    ): Bitmap? {
        return withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val timeUs = timeMs * 1000L
                val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.frameAtTime

                frame?.let { src ->
                    if (src.width > targetWidth || src.height > targetHeight) {
                        val scale = maxOf(targetWidth.toFloat() / src.width, targetHeight.toFloat() / src.height)
                        val scaledW = (src.width * scale).toInt()
                        val scaledH = (src.height * scale).toInt()
                        Bitmap.createScaledBitmap(src, scaledW, scaledH, true)
                    } else {
                        src
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                null
            } finally {
                try {
                    retriever.release()
                } catch (e: Exception) {
                    // Ignore
                }
            }
        }
    }

    /**
     * 書き出し用：動画を 1 回だけ開いて、何フレームでも取り出せるようにする。
     * 必ず close() すること。
     *
     * 高速化：以前は 1 コマごとに MediaMetadataRetriever で「シーク → デコード」していたので、
     * 1 コマ取り出すたびに近くのキーフレームからデコードし直しになり、とても遅かった。
     * 今は動画を最初から順番に 1 回だけデコードしていく（SequentialVideoDecoder）。
     * 端末が対応していない形式などで失敗したときは、従来の方法に自動で切り替わる。
     *
     * 注意：時刻は「だんだん増える順」に呼ぶこと（同じ時刻の繰り返しは OK）。
     */
    class VideoFrameReader(context: Context, uri: Uri) {
        private val retriever = MediaMetadataRetriever().apply { setDataSource(context, uri) }

        // 向き補正後の元動画のサイズ（縦横比を崩さずに縮小するため）
        private val srcW: Int
        private val srcH: Int

        init {
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { srcW = h; srcH = w } else { srcW = w; srcH = h }
        }

        private var sequential: SequentialVideoDecoder? = try {
            SequentialVideoDecoder(context, uri)
        } catch (e: Throwable) {
            e.printStackTrace()
            null
        }

        /** timeMs の位置にいちばん近い 1 フレームを、targetWidth×targetHeight を覆う大きさで返す */
        fun frameAt(timeMs: Long, targetWidth: Int, targetHeight: Int): Bitmap? {
            val seq = sequential
            if (seq != null) {
                try {
                    val bmp = seq.frameAt(timeMs.coerceAtLeast(0L) * 1000L, targetWidth, targetHeight)
                    if (bmp != null) return bmp
                } catch (e: Throwable) {
                    // この端末・この動画では連続デコードが使えない → 従来の方法に切り替える
                    e.printStackTrace()
                    seq.close()
                    sequential = null
                }
            }
            return retrieverFrameAt(timeMs, targetWidth, targetHeight)
        }

        /** 従来の方法（1 コマごとにシーク。遅いが、どんな動画でも動く） */
        private fun retrieverFrameAt(timeMs: Long, targetWidth: Int, targetHeight: Int): Bitmap? {
            val timeUs = timeMs.coerceAtLeast(0L) * 1000L
            return try {
                var frame: Bitmap? = null
                if (Build.VERSION.SDK_INT >= 27 && srcW > 0 && srcH > 0) {
                    val scale = maxOf(targetWidth.toFloat() / srcW, targetHeight.toFloat() / srcH).coerceAtMost(1f)
                    frame = retriever.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        (srcW * scale).toInt().coerceAtLeast(2),
                        (srcH * scale).toInt().coerceAtLeast(2)
                    )
                }
                if (frame == null) {
                    frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                        ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                frame?.let { src ->
                    if (src.width > targetWidth * 2 || src.height > targetHeight * 2) {
                        val scale = maxOf(targetWidth.toFloat() / src.width, targetHeight.toFloat() / src.height)
                        val scaled = Bitmap.createScaledBitmap(
                            src,
                            (src.width * scale).toInt().coerceAtLeast(1),
                            (src.height * scale).toInt().coerceAtLeast(1),
                            true
                        )
                        if (scaled !== src) src.recycle()
                        scaled
                    } else {
                        src
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }

        fun close() {
            try { sequential?.close() } catch (_: Exception) { }
            sequential = null
            try { retriever.release() } catch (_: Exception) { }
        }
    }

    /**
     * 動画を先頭から順番に 1 回だけデコードして、指定した時刻にいちばん近いコマを返す。
     * ・最初の 1 回だけ、開始位置の手前のキーフレームまでシークする
     * ・欲しい時刻より前のコマは色変換せずに捨てる（デコードだけ）
     * ・色変換（YUV → ARGB）は、使うコマだけを出力サイズに縮めながら行う
     * ・向き（rotation）も補正する
     */
    private class SequentialVideoDecoder(context: Context, uri: Uri) {
        private val extractor = MediaExtractor()
        private var codec: MediaCodec? = null
        private var rotation = 0
        private var frameDurUs = 33_333L
        private val info = MediaCodec.BufferInfo()

        private var started = false
        private var inputEos = false
        private var outputEos = false
        private var lastRequestUs = Long.MIN_VALUE
        private var fullRangeDecided: Boolean? = null
        private var hdrMode = -1                       // -1 = 未判定, 0 = SDR, 1 = HLG, 2 = PQ
        private val hdrLinear = FloatArray(256)        // 8bit の信号値 → 光の量（0〜、1.0 = SDR の白）
        private val gammaLut = IntArray(4096)          // 光の量 0〜1 → SDR の 8bit 値

        // 最後に色変換したコマ（同じコマを何度も求められたとき用）
        private var cachePtsUs = NONE
        private var cachePixels: IntArray? = null
        private var cacheW = 0
        private var cacheH = 0
        private var cacheTargetW = 0
        private var cacheTargetH = 0

        // 平面データのコピー先（毎コマ作り直さない）
        private var yArr = ByteArray(0)
        private var uArr = ByteArray(0)
        private var vArr = ByteArray(0)

        init {
            try {
                extractor.setDataSource(context, uri, null)
                var track = -1
                var fmt: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/")) {
                        track = i
                        fmt = f
                        break
                    }
                }
                if (track < 0 || fmt == null) throw IllegalStateException("No video track found")
                extractor.selectTrack(track)

                rotation = if (fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                    ((fmt.getInteger(MediaFormat.KEY_ROTATION) % 360) + 360) % 360
                } else 0

                if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    val fr = try { fmt.getInteger(MediaFormat.KEY_FRAME_RATE) } catch (_: Exception) {
                        try { fmt.getFloat(MediaFormat.KEY_FRAME_RATE).toInt() } catch (_: Exception) { 0 }
                    }
                    if (fr in 1..240) frameDurUs = 1_000_000L / fr
                }

                val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
                codec = c
                c.configure(fmt, null, null, 0)
                c.start()
            } catch (e: Throwable) {
                close()
                throw e
            }
        }

        /** timeUs にいちばん近いコマを、targetW×targetH を覆う大きさ（元より大きくはしない）で返す */
        fun frameAt(timeUs: Long, targetW: Int, targetH: Int): Bitmap? {
            val c = codec ?: return null
            val half = frameDurUs / 2
            val sameTarget = cacheTargetW == targetW && cacheTargetH == targetH

            // 時刻が戻された・出力サイズが変わった・最初の 1 回 → 先頭の手前のキーフレームまでシーク
            if (!started || timeUs < lastRequestUs || (cachePtsUs != NONE && !sameTarget)) {
                extractor.seekTo(timeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                c.flush()
                started = true
                inputEos = false
                outputEos = false
                cachePtsUs = NONE
            }
            lastRequestUs = timeUs

            // 前に変換したコマのほうが近い（まだ次のコマに替わる時刻ではない）ならそれを使う
            if (cachePtsUs != NONE && (timeUs <= cachePtsUs + half || outputEos)) return cacheBitmap()
            if (outputEos) return null

            var idle = 0
            while (!outputEos) {
                var progressed = false

                // 入力：圧縮データをデコーダに渡す
                if (!inputEos) {
                    val ii = c.dequeueInputBuffer(0)
                    if (ii >= 0) {
                        val buf = c.getInputBuffer(ii)
                        val n = if (buf != null) extractor.readSampleData(buf, 0) else -1
                        if (n < 0) {
                            c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            c.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }

                // 出力：デコードされたコマを受け取る
                val oi = c.dequeueOutputBuffer(info, 4_000L)
                if (oi >= 0) {
                    progressed = true
                    val ptsUs = info.presentationTimeUs
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    // 欲しい時刻より半コマ以上前のコマは、色変換せずに捨てる
                    val take = info.size > 0 && ptsUs + half >= timeUs
                    if (take) {
                        val img = c.getOutputImage(oi)
                            ?: throw IllegalStateException("This device's decoder cannot extract images")
                        try {
                            convert(c, img, targetW, targetH)
                        } finally {
                            img.close()
                        }
                        cachePtsUs = ptsUs
                        cacheTargetW = targetW
                        cacheTargetH = targetH
                    }
                    c.releaseOutputBuffer(oi, false)
                    if (eos) outputEos = true
                    if (take) return cacheBitmap()
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || oi == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                    progressed = true
                }

                if (progressed) idle = 0 else if (++idle > 2500) {
                    throw IllegalStateException("Video decoding is not progressing")
                }
            }
            // 最後まで読んだ：最後に取れたコマがあればそれを、無ければ null
            return if (cachePtsUs != NONE) cacheBitmap() else null
        }

        private fun cacheBitmap(): Bitmap? {
            val px = cachePixels ?: return null
            return Bitmap.createBitmap(px, cacheW, cacheH, Bitmap.Config.ARGB_8888)
        }

        /** YUV の 1 コマを、向きを直しながら出力サイズ（cover）の ARGB に変換して cachePixels に入れる */
        private fun convert(c: MediaCodec, img: Image, targetW: Int, targetH: Int) {
            if (img.format != ImageFormat.YUV_420_888) {
                throw IllegalStateException("Unsupported pixel format (${img.format})")
            }
            val crop = img.cropRect
            val rawW = crop.width()
            val rawH = crop.height()
            val swap = rotation == 90 || rotation == 270
            val dispW = if (swap) rawH else rawW
            val dispH = if (swap) rawW else rawH

            val scale = minOf(1f, maxOf(targetW.toFloat() / dispW, targetH.toFloat() / dispH))
            val outW = (dispW * scale).toInt().coerceAtLeast(2)
            val outH = (dispH * scale).toInt().coerceAtLeast(2)

            val planes = img.planes
            val yRow = planes[0].rowStride
            val yPix = planes[0].pixelStride
            val uRow = planes[1].rowStride
            val uPix = planes[1].pixelStride
            val vRow = planes[2].rowStride
            val vPix = planes[2].pixelStride
            yArr = readPlane(planes[0].buffer, yArr)
            uArr = readPlane(planes[1].buffer, uArr)
            vArr = readPlane(planes[2].buffer, vArr)
            val yA = yArr
            val uA = uArr
            val vA = vArr

            // 色の計算式（出力側の指定があればそれに従う。無ければ HD 以上は BT.709、それ以外は BT.601）
            var std = 0
            try {
                val of = c.outputFormat
                if (of.containsKey(MediaFormat.KEY_COLOR_STANDARD)) std = of.getInteger(MediaFormat.KEY_COLOR_STANDARD)
                // HDR（HLG / HDR10）の動画は、そのまま変換すると色があせるので、
                // 自前で SDR に変換する（hdrMode: 1 = HLG, 2 = HDR10(PQ)）
                if (hdrMode < 0) {
                    hdrMode = 0
                    if (of.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                        val tr = of.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                        if (tr == MediaFormat.COLOR_TRANSFER_HLG) hdrMode = 1
                        else if (tr == MediaFormat.COLOR_TRANSFER_ST2084) hdrMode = 2
                    }
                    if (hdrMode != 0) buildHdrTables(hdrMode)
                }
            } catch (e: IllegalStateException) {
                throw e
            } catch (_: Exception) { }

            // 輝度の範囲（制限 16〜235 / 全範囲 0〜255）。端末が申告する値は当てにならないことがあるので、
            // 最初のコマの中身を見て決める（0 や 255 の近くに画素が十分あれば全範囲）
            if (fullRangeDecided == null) {
                var extreme = 0L
                var total = 0L
                var j = 0
                while (j < rawH) {
                    val rowBase = (crop.top + j) * yRow + crop.left * yPix
                    var i = 0
                    while (i < rawW) {
                        val yv0 = yArr[rowBase + i * yPix].toInt() and 0xFF
                        if (yv0 < 10 || yv0 > 245) extreme++
                        total++
                        i += 4
                    }
                    j += 4
                }
                fullRangeDecided = total > 0 && extreme * 500 > total   // 0.2% より多ければ全範囲
            }
            val fullRange = fullRangeDecided == true
            val rV: Int; val gU: Int; val gV: Int; val bU: Int
            when {
                hdrMode > 0 || std == MediaFormat.COLOR_STANDARD_BT2020 -> { rV = 1510; gU = 168; gV = 585; bU = 1927 }
                std == MediaFormat.COLOR_STANDARD_BT709 || (std == 0 && dispH >= 720) -> { rV = 1613; gU = 192; gV = 479; bU = 1900 }
                else -> { rV = 1436; gU = 352; gV = 731; bU = 1815 }
            }
            val yScale = if (fullRange) 1024 else 1192
            val yOff = if (fullRange) 0 else 16

            // 出力の 1 画素ごとに「元のどの画素か」を決める（最近傍）
            val xs = IntArray(outW) { (((it + 0.5f) * dispW / outW).toInt()).coerceIn(0, dispW - 1) }
            val ys = IntArray(outH) { (((it + 0.5f) * dispH / outH).toInt()).coerceIn(0, dispH - 1) }

            var out = cachePixels
            if (out == null || out.size != outW * outH) {
                out = IntArray(outW * outH)
                cachePixels = out
            }
            cacheW = outW
            cacheH = outH

            val left = crop.left
            val top = crop.top
            val rot = rotation
            var o = 0
            for (oy in 0 until outH) {
                val dy = ys[oy]
                for (ox in 0 until outW) {
                    val dx = xs[ox]
                    val rx: Int
                    val ry: Int
                    when (rot) {
                        90 -> { rx = dy; ry = rawH - 1 - dx }
                        180 -> { rx = rawW - 1 - dx; ry = rawH - 1 - dy }
                        270 -> { rx = rawW - 1 - dy; ry = dx }
                        else -> { rx = dx; ry = dy }
                    }
                    val py = top + ry
                    val px = left + rx
                    val yv = (yA[py * yRow + px * yPix].toInt() and 0xFF) - yOff
                    val u = (uA[(py shr 1) * uRow + (px shr 1) * uPix].toInt() and 0xFF) - 128
                    val v = (vA[(py shr 1) * vRow + (px shr 1) * vPix].toInt() and 0xFF) - 128
                    val yy = yv * yScale
                    var r = (yy + rV * v) shr 10
                    var g = (yy - gU * u - gV * v) shr 10
                    var b = (yy + bU * u) shr 10
                    if (r < 0) r = 0 else if (r > 255) r = 255
                    if (g < 0) g = 0 else if (g > 255) g = 255
                    if (b < 0) b = 0 else if (b > 255) b = 255
                    if (hdrMode > 0) {
                        // 信号 → 光の量 → 色域を BT.2020 から BT.709 へ → 白に向かってなだらかに丸める → SDR のガンマ
                        val lr = hdrLinear[r]
                        val lg = hdrLinear[g]
                        val lb = hdrLinear[b]
                        val r7 = 1.6605f * lr - 0.5876f * lg - 0.0728f * lb
                        val g7 = -0.1246f * lr + 1.1329f * lg - 0.0083f * lb
                        val b7 = -0.0182f * lr - 0.1006f * lg + 1.1187f * lb
                        r = gammaLut[toneIndex(r7)]
                        g = gammaLut[toneIndex(g7)]
                        b = gammaLut[toneIndex(b7)]
                    }
                    out[o++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }

        /** 光の量を、白（1.0）になだらかに近づけて 0〜4095 の番号にする */
        private fun toneIndex(x: Float): Int {
            if (x <= 0f) return 0
            val y = if (x <= 0.7f) x else 0.7f + 0.3f * (1f - Math.exp(((0.7f - x) / 0.3f).toDouble()).toFloat())
            val i = (y * 4095f + 0.5f).toInt()
            return if (i > 4095) 4095 else i
        }

        /** HDR → SDR 変換用の表を作る（8bit の信号値は 256 通りしかないので、表引きで速い） */
        private fun buildHdrTables(mode: Int) {
            for (i in 0 until 256) {
                val e = i / 255.0
                val lin: Double
                if (mode == 1) {
                    // HLG の逆変換。信号 0.75（= 基準の白）が光の量 1.0 になるよう揃える
                    val a = 0.17883277
                    val b = 0.28466892
                    val c = 0.55991073
                    val scene = if (e <= 0.5) e * e / 3.0 else (Math.exp((e - c) / a) + b) / 12.0
                    lin = scene / 0.2649
                } else {
                    // HDR10(PQ) の逆変換。基準の白 203 ニトが光の量 1.0
                    val m1 = 0.1593017578125
                    val m2 = 78.84375
                    val c1 = 0.8359375
                    val c2 = 18.8515625
                    val c3 = 18.6875
                    val p = Math.pow(e, 1.0 / m2)
                    val nits = 10000.0 * Math.pow(Math.max(p - c1, 0.0) / (c2 - c3 * p), 1.0 / m1)
                    lin = nits / 203.0
                }
                hdrLinear[i] = lin.toFloat()
            }
            for (i in 0 until 4096) {
                val x = i / 4095.0
                val g = if (x <= 0.0031308) 12.92 * x else 1.055 * Math.pow(x, 1.0 / 2.4) - 0.055
                gammaLut[i] = Math.round(g * 255.0).toInt().coerceIn(0, 255)
            }
        }

        private fun readPlane(buf: java.nio.ByteBuffer, reuse: ByteArray): ByteArray {
            buf.rewind()
            val n = buf.remaining()
            val arr = if (reuse.size >= n) reuse else ByteArray(n)
            buf.get(arr, 0, n)
            return arr
        }

        fun close() {
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            codec = null
            try { extractor.release() } catch (_: Exception) { }
        }

        companion object {
            private const val NONE = Long.MIN_VALUE / 4
        }
    }
}