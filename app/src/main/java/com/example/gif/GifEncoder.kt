package com.example.gif

import android.graphics.Bitmap
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * GIF 画質・容量プリセット。
 * すべてのプリセットで最大 30 秒の書き出し（maxFrames × frameDelayMs >= 30,000ms）に対応する。
 */
enum class GifQuality(
    val frameDelayMs: Int,
    val maxFrames: Int,
    val maxColors: Int,
    val noiseThreshold: Int,
    val ditherStrength: Float,
    val maxLongSidePhoto: Int,
    val presetScale: Float,
    val adaptiveMaxDelayMs: Int,
    val adaptiveQuietRatio: Float,
    val allowGlobalPalette: Boolean,
    val globalPaletteMaxAvgErrSq: Int,
    val globalPaletteMaxPeakErrSq: Int
) {
    /** 容量重視：解像度と色数を抑え、ノイズ抑制と可変間隔を強めに効かせる */
    LITE(
        frameDelayMs = 50,
        maxFrames = 600,
        maxColors = 128,
        noiseThreshold = 28,
        ditherStrength = 0.0f,
        maxLongSidePhoto = 384,
        presetScale = 0.85f,
        adaptiveMaxDelayMs = 100,
        adaptiveQuietRatio = 0.0004f,
        allowGlobalPalette = true,
        globalPaletteMaxAvgErrSq = 450,
        globalPaletteMaxPeakErrSq = 3600
    ),

    /** 標準バランス：33.3fps（30ms）の滑らかさと軽量化を両立 */
    BALANCED(
        frameDelayMs = 30,
        maxFrames = 1000,
        maxColors = 256,
        noiseThreshold = 16,
        ditherStrength = 0.5f,
        maxLongSidePhoto = 480,
        presetScale = 1.0f,
        adaptiveMaxDelayMs = 90,
        adaptiveQuietRatio = 0.0002f,
        allowGlobalPalette = true,
        globalPaletteMaxAvgErrSq = 220,
        globalPaletteMaxPeakErrSq = 2000
    ),

    /** 画質重視：ノイズ許容ゼロのロスレス差分＋ディザリング強め＋33.3fps（30ms） */
    HIGH(
        frameDelayMs = 30,
        maxFrames = 1000,
        maxColors = 256,
        noiseThreshold = 0,
        ditherStrength = 0.85f,
        maxLongSidePhoto = 480,
        presetScale = 1.0f,
        adaptiveMaxDelayMs = 60,
        adaptiveQuietRatio = 0.0f,
        allowGlobalPalette = true,
        globalPaletteMaxAvgErrSq = 90,
        globalPaletteMaxPeakErrSq = 900
    )
}

/**
 * 1 フレームのエンコード設定。
 */
data class GifEncodeOptions(
    val maxColors: Int = 256,
    val noiseThreshold: Int = 0,
    val ditherStrength: Float = 0f,
    val deferredClear: Boolean = true,
    val globalPaletteMaxAvgErrSq: Int = 220,
    val globalPaletteMaxPeakErrSq: Int = 2000
) {
    companion object {
        val LOSSLESS = GifEncodeOptions(
            maxColors = 256,
            noiseThreshold = 0,
            ditherStrength = 0f,
            deferredClear = true
        )

        fun fromQuality(quality: GifQuality): GifEncodeOptions = GifEncodeOptions(
            maxColors = quality.maxColors,
            noiseThreshold = quality.noiseThreshold,
            ditherStrength = quality.ditherStrength,
            deferredClear = true,
            globalPaletteMaxAvgErrSq = quality.globalPaletteMaxAvgErrSq,
            globalPaletteMaxPeakErrSq = quality.globalPaletteMaxPeakErrSq
        )
    }
}

/**
 * 差分フレーム（前コマから変化した最小の矩形と、その中の画素）。
 * pixels の各要素：
 *  ・0            = 変化なし（透明にして前コマの画素を残す）
 *  ・0xFFRRGGBB   = 変化あり（不透明で描画する）
 */
class FrameDelta(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val pixels: IntArray,
    val hasTransparency: Boolean,
    val changedCount: Int = pixels.size,
    val changedRatio: Float = 1f
)

/**
 * 1 コマ分のエンコード結果（Graphic Control Extension を除いた本体）。
 * transparentIndex >= 0 のとき、その番号を透明色として GCE に書き込む。
 */
class EncodedFrame(
    val body: ByteArray,
    val transparentIndex: Int,
    val usedGlobalColorTable: Boolean = false
)

/**
 * 量子化フィードバック付きエンコード結果。
 */
class EncodedDeltaResult(
    val frame: EncodedFrame,
    val quantizedPixels: IntArray
)

/** 知覚重み付き RGB 差分（|dR|*2 + |dG|*4 + |dB|*3）。人間の目が敏感な緑を重く扱う */
internal fun perceptualRgbDiff(c1: Int, c2: Int): Int {
    val dr = abs(((c1 shr 16) and 0xFF) - ((c2 shr 16) and 0xFF))
    val dg = abs(((c1 shr 8) and 0xFF) - ((c2 shr 8) and 0xFF))
    val db = abs((c1 and 0xFF) - (c2 and 0xFF))
    return dr * 2 + dg * 4 + db * 3
}

/** 知覚重み付き RGB 距離の 2 乗（最近傍色検索用） */
internal fun perceptualColorDistSq(r1: Int, g1: Int, b1: Int, r2: Int, g2: Int, b2: Int): Int {
    val dr = r1 - r2
    val dg = g1 - g2
    val db = b1 - b2
    return dr * dr * 2 + dg * dg * 4 + db * db * 3
}

/**
 * 前コマと現在コマを比較し、変化した最小の矩形（差分フレーム）を切り出す。
 * 状態を持つので、必ず 1 本のスレッドから順番どおりに呼ぶ。
 *
 *  ・[noiseThreshold] > 0 のとき、知覚差分がしきい値以下の微小ノイズ（動画圧縮ノイズ等）を
 *    変化なし（透明）とみなして容量を抑える。
 *  ・量子化フィードバック（[nextDeltaForFeedback] + [commitQuantized]）を使うと、
 *    「実際に画面に出た量子化後の色」と「直前の元色」の両方を保持し、
 *    パレット丸めによる不要な再描画やチラつきを防ぐ。
 */
class GifDeltaTracker(
    private val width: Int,
    private val height: Int,
    private val noiseThreshold: Int = 0
) {
    /** 画面上に実際に出力されている色（フィードバック未使用時は元色と同じ） */
    private var prevOutputPixels: IntArray? = null

    /** 直前に採用された元色（パレット丸め差で同一画素が毎コマ再描画されるのを防ぐ） */
    private var prevSourcePixels: IntArray? = null

    /**
     * 現在コマから差分を作る（即時コミット版・互換用）。
     *  ・前コマから変化なし（またはしきい値以下のノイズのみ）なら null
     *  ・変化があれば最小矩形の [FrameDelta] を返す
     */
    fun nextDelta(curPixels: IntArray): FrameDelta? {
        val delta = nextDeltaForFeedback(curPixels) ?: return null
        commitQuantized(delta, curPixels, quantizedDeltaPixels = null)
        return delta
    }

    /**
     * 現在コマから差分候補だけを切り出す（まだ [prevOutputPixels] は更新しない）。
     * 戻り値が null でなかったら、エンコード完了後に必ず [commitQuantized] を呼ぶか、
     * 可変フレーム間隔でスキップするなら呼ばずに破棄する。
     */
    fun nextDeltaForFeedback(curPixels: IntArray): FrameDelta? {
        val total = width * height
        val prevOut = prevOutputPixels
        val prevSrc = prevSourcePixels
        if (prevOut == null || prevSrc == null) {
            val copy = IntArray(total)
            for (i in 0 until total) {
                copy[i] = (curPixels[i] and 0x00FFFFFF) or OPAQUE_ALPHA
            }
            return FrameDelta(
                left = 0,
                top = 0,
                width = width,
                height = height,
                pixels = copy,
                hasTransparency = false,
                changedCount = total,
                changedRatio = 1f
            )
        }

        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        var changedCount = 0

        var idx = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val cur = (curPixels[idx] and 0x00FFFFFF) or OPAQUE_ALPHA
                if (isChanged(cur, prevOut[idx], prevSrc[idx])) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    changedCount++
                }
                idx++
            }
        }

        if (changedCount == 0) return null

        val cropW = maxX - minX + 1
        val cropH = maxY - minY + 1
        val cropSize = cropW * cropH
        val unchangedInCrop = cropSize - changedCount
        // ほぼ全面が変化したコマでは透明色用に 1 色削るメリットがないので、色表フルで使う
        val useTransparency = unchangedInCrop >= MIN_TRANSPARENT_PIXELS &&
            unchangedInCrop * 100 >= cropSize

        val outPixels = IntArray(cropSize)
        var dst = 0
        for (y in minY..maxY) {
            var src = y * width + minX
            for (x in minX..maxX) {
                val cur = (curPixels[src] and 0x00FFFFFF) or OPAQUE_ALPHA
                val changed = isChanged(cur, prevOut[src], prevSrc[src])
                outPixels[dst] = if (changed) {
                    cur
                } else {
                    if (useTransparency) 0 else prevOut[src]
                }
                src++
                dst++
            }
        }

        return FrameDelta(
            left = minX,
            top = minY,
            width = cropW,
            height = cropH,
            pixels = outPixels,
            hasTransparency = useTransparency,
            changedCount = changedCount,
            changedRatio = changedCount.toFloat() / total.toFloat()
        )
    }

    /**
     * 採用された差分フレームを状態へ反映する。
     * [quantizedDeltaPixels] が渡された場合、非透明画素の [prevOutputPixels] には
     * 実際に書き出された量子化後の RGB を記録する。
     */
    fun commitQuantized(
        delta: FrameDelta,
        curPixels: IntArray,
        quantizedDeltaPixels: IntArray?
    ) {
        val total = width * height
        var prevOut = prevOutputPixels
        var prevSrc = prevSourcePixels
        if (prevOut == null || prevSrc == null) {
            prevOut = IntArray(total)
            prevSrc = IntArray(total)
            for (i in 0 until total) {
                val srcColor = (curPixels[i] and 0x00FFFFFF) or OPAQUE_ALPHA
                prevSrc[i] = srcColor
                prevOut[i] = if (quantizedDeltaPixels != null) {
                    (quantizedDeltaPixels[i] and 0x00FFFFFF) or OPAQUE_ALPHA
                } else {
                    srcColor
                }
            }
            prevOutputPixels = prevOut
            prevSourcePixels = prevSrc
            return
        }

        var dst = 0
        for (y in delta.top until delta.top + delta.height) {
            var src = y * width + delta.left
            for (x in delta.left until delta.left + delta.width) {
                val dPx = delta.pixels[dst]
                if (!delta.hasTransparency || dPx != 0) {
                    val orig = (curPixels[src] and 0x00FFFFFF) or OPAQUE_ALPHA
                    prevSrc[src] = orig
                    prevOut[src] = if (quantizedDeltaPixels != null) {
                        val qPx = quantizedDeltaPixels[dst]
                        if (qPx != 0) (qPx and 0x00FFFFFF) or OPAQUE_ALPHA else orig
                    } else {
                        orig
                    }
                }
                src++
                dst++
            }
        }
    }

    private fun isChanged(cur: Int, prevOut: Int, prevSrc: Int): Boolean {
        if (cur == prevSrc) return false
        if (noiseThreshold <= 0) return cur != prevOut
        return perceptualRgbDiff(cur, prevOut) > noiseThreshold
    }

    private companion object {
        const val OPAQUE_ALPHA = -0x1000000 // 0xFF000000
        const val MIN_TRANSPARENT_PIXELS = 16
    }
}

/**
 * GIF89a エンコーダ。
 *
 * 画質・滑らかさ・容量を最適化する仕組み：
 *  1. フレーム間差分＋知覚ノイズしきい値（微小ノイズを透明扱いして容量削減）
 *  2. 量子化フィードバック追跡（パレット丸めによる不要な再描画とチラつきを防止）
 *  3. 最小矩形クロップ＋同一・低変化フレームの可変遅延マージ
 *  4. 共有グローバルパレット（条件を満たすコマは LCT 出力を省略し最大 768B/コマ削減）
 *  5. 最近傍色（知覚重み付き）＋透明保護・しきい値付きサーペンタイン誤差拡散ディザリング
 *  6. 遅延クリア（Deferred Clear）対応 LZW エンコーダ
 */
class GifEncoder {
    private var delayMs: Int = 40
    private var repeatCount: Int = 0 // 0 = 無限ループ
    private var headerWritten: Boolean = false
    private var out: OutputStream? = null

    private var globalPalette: IntArray? = null
    private var deltaTracker: GifDeltaTracker? = null
    private var pendingFrame: EncodedFrame? = null
    private var pendingDelayMs: Int = 0

    fun setDelay(ms: Int) {
        delayMs = ms
    }

    fun setRepeat(count: Int) {
        repeatCount = count
    }

    fun start(outputStream: OutputStream): Boolean {
        out = outputStream
        headerWritten = false
        globalPalette = null
        deltaTracker = null
        pendingFrame = null
        pendingDelayMs = 0
        return try {
            writeString("GIF89a") // Header
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 画面の大きさとループ設定を書く（最初のコマの前に 1 回だけ）。
     * [globalPalette] に色表を渡すと Global Color Table として書き出し、
     * 以降のコマが条件を満たすときに Local Color Table を省略できる。
     */
    fun begin(w: Int, h: Int, globalPalette: IntArray? = null) {
        val stream = out ?: return
        if (headerWritten) return
        val gct = globalPalette?.takeIf { it.isNotEmpty() && it.size <= 255 }
        this.globalPalette = gct
        writeLogicalScreenDescriptor(stream, w, h, gct)
        if (gct != null) {
            writeColorTable(stream, gct, gct.size + 1)
        }
        writeNetscapeExtension(stream, repeatCount)
        headerWritten = true
    }

    /**
     * 差分エンコード済みのフレームを追加する（必ず順番どおりに呼ぶ）。
     * 前のフレームの遅延時間を確定してから書き出し、今回のフレームは次コマ結合用に保持する。
     */
    fun writeEncodedFrame(frame: EncodedFrame, frameDelayMs: Int = delayMs) {
        flushPendingFrame()
        pendingFrame = frame
        pendingDelayMs = max(1, frameDelayMs)
    }

    /** 前コマと完全に同一（または低変化で統合）だったとき、直前フレームの表示時間を延ばすだけにする */
    fun addDuplicateDelay(extraDelayMs: Int = delayMs) {
        if (pendingFrame != null) {
            pendingDelayMs += max(0, extraDelayMs)
        }
    }

    /** 完成済み 1 コマ分のデータ（GCE 込み）をそのまま書き込む（互換用） */
    fun writeFrame(data: ByteArray) {
        flushPendingFrame()
        out?.write(data)
    }

    /** 画素配列を差分最適化付きで追加する（シングルスレッド用） */
    fun addFramePixels(
        pixels: IntArray,
        w: Int,
        h: Int,
        frameDelayMs: Int = delayMs,
        options: GifEncodeOptions = GifEncodeOptions.LOSSLESS
    ): Boolean {
        if (out == null) return false
        begin(w, h)
        val tracker = deltaTracker ?: GifDeltaTracker(w, h, options.noiseThreshold).also { deltaTracker = it }
        val delta = tracker.nextDeltaForFeedback(pixels)
        if (delta == null) {
            addDuplicateDelay(frameDelayMs)
        } else {
            val encoded = encodeDeltaFrameWithFeedback(delta, options, fixedPalette = globalPalette)
            tracker.commitQuantized(delta, pixels, encoded.quantizedPixels)
            writeEncodedFrame(encoded.frame, frameDelayMs)
        }
        return true
    }

    /** Bitmap を 1 枚渡して追加する（シングルスレッド用・差分最適化あり） */
    fun addFrame(bitmap: Bitmap): Boolean {
        if (out == null) return false
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return addFramePixels(pixels, w, h, delayMs)
    }

    fun finish(): Boolean {
        val stream = out ?: return false
        return try {
            flushPendingFrame()
            stream.write(0x3B) // GIF Trailer
            stream.flush()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun flushPendingFrame() {
        val frame = pendingFrame ?: return
        val stream = out ?: return
        // 四捨五入で 1/100 秒単位に変換（30ms -> 3, 40ms -> 4, 50ms -> 5）
        val delayHundredths = ((pendingDelayMs + 5) / 10).coerceIn(1, MAX_DELAY_HUNDREDTHS)
        writeGraphicControlExtension(stream, delayHundredths, frame.transparentIndex)
        stream.write(frame.body)
        pendingFrame = null
        pendingDelayMs = 0
    }

    private fun writeLogicalScreenDescriptor(os: OutputStream, w: Int, h: Int, gct: IntArray?) {
        writeShort(os, w)
        writeShort(os, h)
        if (gct != null) {
            val sizeCode = calculateTableSizeCode(gct.size + 1)
            os.write(0xF0 or sizeCode) // GCT flag=1, color res=7, sort=0, sizeCode
        } else {
            os.write(0x70) // GCT flag=0
        }
        os.write(0)
        os.write(0)
    }

    private fun writeNetscapeExtension(os: OutputStream, repeats: Int) {
        os.write(0x21)
        os.write(0xFF)
        os.write(11)
        writeString("NETSCAPE2.0")
        os.write(3)
        os.write(1)
        writeShort(os, repeats)
        os.write(0)
    }

    private fun writeString(str: String) {
        val stream = out ?: return
        for (ch in str) {
            stream.write(ch.code)
        }
    }

    companion object {
        private const val MAX_DELAY_HUNDREDTHS = 65535

        /**
         * 先頭フレームなどから共有グローバルパレット候補（最大 255 色）を作る。
         * 1 スロットを透明色用に予約するため、戻り値のサイズは常に 1..255。
         */
        fun buildGlobalPalette(pixels: IntArray, maxColors: Int = 255): IntArray {
            val capped = maxColors.coerceIn(1, 255)
            val quantizer = FastColorQuantizer(
                pixels = pixels,
                hasTransparency = false,
                maxColorsLimit = capped,
                ditherStrength = 0f,
                fixedPalette = null,
                recordQuantizedPixels = false
            )
            return quantizer.palette
        }

        /**
         * 差分フレームが共有グローバルパレットで十分な精度を保てるか判定する。
         * 最大 1024 画素を均等サンプリングして高速にチェックする。
         */
        fun canReuseGlobalPalette(
            delta: FrameDelta,
            globalPalette: IntArray,
            maxAvgErrSq: Int,
            maxPeakErrSq: Int
        ): Boolean {
            if (globalPalette.isEmpty() || globalPalette.size > 255) return false
            val pixels = delta.pixels
            val n = pixels.size
            if (n == 0) return false
            val step = max(1, n / 1024)
            var sumErr = 0L
            var peakErr = 0
            var sampled = 0
            val cache = IntArray(32768) { -1 }

            var i = 0
            while (i < n) {
                val p = pixels[i]
                i += step
                if (delta.hasTransparency && p == 0) continue
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val k = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
                var bestIdx = cache[k]
                if (bestIdx < 0) {
                    bestIdx = findNearestPaletteIndex(r, g, b, globalPalette)
                    cache[k] = bestIdx
                }
                val pc = globalPalette[bestIdx]
                val err = perceptualColorDistSq(
                    r, g, b,
                    (pc shr 16) and 0xFF,
                    (pc shr 8) and 0xFF,
                    pc and 0xFF
                )
                sumErr += err
                if (err > peakErr) {
                    peakErr = err
                    if (peakErr > maxPeakErrSq) return false
                }
                sampled++
            }
            if (sampled == 0) return true
            return (sumErr / sampled) <= maxAvgErrSq
        }

        /**
         * 差分フレームから 1 コマ分の本体（Image Descriptor + [Local Color Table] + LZW）を作る。
         * 状態を持たないので、複数スレッドから同時に呼べる。
         */
        fun encodeDeltaFrame(
            delta: FrameDelta,
            options: GifEncodeOptions = GifEncodeOptions.LOSSLESS,
            fixedPalette: IntArray? = null
        ): EncodedFrame = encodeDeltaFrameWithFeedback(
            delta = delta,
            options = options,
            fixedPalette = fixedPalette,
            recordQuantizedPixels = false
        ).frame

        /**
         * 差分フレームをエンコードしつつ、量子化後の RGB 配列も返す（フィードバック追跡用）。
         */
        fun encodeDeltaFrameWithFeedback(
            delta: FrameDelta,
            options: GifEncodeOptions = GifEncodeOptions.LOSSLESS,
            fixedPalette: IntArray? = null,
            recordQuantizedPixels: Boolean = true
        ): EncodedDeltaResult {
            val useGlobal = fixedPalette != null && canReuseGlobalPalette(
                delta = delta,
                globalPalette = fixedPalette,
                maxAvgErrSq = options.globalPaletteMaxAvgErrSq,
                maxPeakErrSq = options.globalPaletteMaxPeakErrSq
            )
            val quantizer = FastColorQuantizer(
                pixels = delta.pixels,
                width = delta.width,
                height = delta.height,
                hasTransparency = delta.hasTransparency,
                maxColorsLimit = options.maxColors,
                ditherStrength = options.ditherStrength,
                fixedPalette = if (useGlobal) fixedPalette else null,
                recordQuantizedPixels = recordQuantizedPixels
            )
            val palette = quantizer.palette
            val totalEntries = quantizer.totalPaletteEntries
            val est = max(256, delta.width * delta.height / 4 + (if (useGlobal) 0 else totalEntries * 3) + 128)
            val sink = FastByteSink(est)

            writeImageDescriptor(
                os = sink,
                left = delta.left,
                top = delta.top,
                w = delta.width,
                h = delta.height,
                totalPaletteEntries = totalEntries,
                hasLocalColorTable = !useGlobal
            )
            if (!useGlobal) {
                writeColorTable(sink, palette, totalEntries)
            }

            val lzw = LzwEncoder(
                imgW = delta.width,
                imgH = delta.height,
                pixAry = quantizer.indexedPixels,
                initCodeSize = quantizer.colorDepth,
                deferredClear = options.deferredClear
            )
            lzw.encode(sink)
            val frame = EncodedFrame(
                body = sink.toByteArray(),
                transparentIndex = quantizer.transparentIndex,
                usedGlobalColorTable = useGlobal
            )
            return EncodedDeltaResult(frame, quantizer.quantizedPixels)
        }

        /**
         * 1 コマ分（GCE + 画像の範囲 + 色表 + 圧縮データ）のバイト列を作る（互換用・フルフレーム）。
         * 状態を持たないので、複数スレッドから同時に呼んでよい。
         */
        fun encodeFrameData(pixels: IntArray, w: Int, h: Int, delayMs: Int): ByteArray {
            val opaque = IntArray(w * h) { (pixels[it] and 0x00FFFFFF) or -0x1000000 }
            val encoded = encodeDeltaFrame(FrameDelta(0, 0, w, h, opaque, hasTransparency = false))
            val sink = FastByteSink(encoded.body.size + 16)
            val delayHundredths = ((delayMs + 5) / 10).coerceIn(1, MAX_DELAY_HUNDREDTHS)
            writeGraphicControlExtension(sink, delayHundredths, encoded.transparentIndex)
            sink.write(encoded.body)
            return sink.toByteArray()
        }

        private fun writeGraphicControlExtension(
            os: OutputStream,
            delayHundredths: Int,
            transparentIndex: Int
        ) {
            os.write(0x21)
            os.write(0xF9)
            os.write(4)
            if (transparentIndex >= 0) {
                os.write(0x05) // Disposal method 1 (do not dispose) + transparent color flag
                writeShort(os, delayHundredths)
                os.write(transparentIndex and 0xFF)
            } else {
                os.write(0x04) // Disposal method 1 (do not dispose)
                writeShort(os, delayHundredths)
                os.write(0)
            }
            os.write(0)
        }

        private fun writeImageDescriptor(
            os: OutputStream,
            left: Int,
            top: Int,
            w: Int,
            h: Int,
            totalPaletteEntries: Int,
            hasLocalColorTable: Boolean
        ) {
            os.write(0x2C)
            writeShort(os, left)
            writeShort(os, top)
            writeShort(os, w)
            writeShort(os, h)
            if (hasLocalColorTable) {
                val sizeCode = calculateTableSizeCode(totalPaletteEntries)
                os.write(0x80 or sizeCode)
            } else {
                os.write(0x00) // Global Color Table を再利用
            }
        }

        private fun calculateTableSizeCode(size: Int): Int {
            var k = 1
            var count = 2
            while (count < size && k < 8) {
                k++
                count = count shl 1
            }
            return k - 1
        }

        private fun writeColorTable(os: OutputStream, palette: IntArray, totalPaletteEntries: Int) {
            val tableSize = 1 shl (calculateTableSizeCode(totalPaletteEntries) + 1)
            for (i in 0 until tableSize) {
                if (i < palette.size) {
                    val c = palette[i]
                    os.write((c shr 16) and 0xFF)
                    os.write((c shr 8) and 0xFF)
                    os.write(c and 0xFF)
                } else {
                    os.write(0)
                    os.write(0)
                    os.write(0)
                }
            }
        }

        private fun writeShort(os: OutputStream, value: Int) {
            os.write(value and 0xFF)
            os.write((value shr 8) and 0xFF)
        }
    }
}

internal fun findNearestPaletteIndex(r: Int, g: Int, b: Int, palette: IntArray): Int {
    var bestIdx = 0
    var bestDist = Int.MAX_VALUE
    for (i in palette.indices) {
        val c = palette[i]
        val d = perceptualColorDistSq(
            r, g, b,
            (c shr 16) and 0xFF,
            (c shr 8) and 0xFF,
            c and 0xFF
        )
        if (d < bestDist) {
            bestDist = d
            bestIdx = i
            if (d == 0) break
        }
    }
    return bestIdx
}

/** 同期（ロック）なしの高速なバイト出力。1 コマ分をメモリ上で組み立てるのに使う */
class FastByteSink(initialCapacity: Int) : OutputStream() {
    private var buf = ByteArray(max(initialCapacity, 256))
    private var size = 0

    private fun ensure(extra: Int) {
        val need = size + extra
        if (need > buf.size) {
            buf = buf.copyOf(max(need, buf.size * 2))
        }
    }

    override fun write(b: Int) {
        ensure(1)
        buf[size++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        ensure(len)
        System.arraycopy(b, off, buf, size, len)
        size += len
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

/**
 * 1 フレーム（または差分領域）の画素から最大 256 色（透明ありのときは最大 255 色＋透明 1 色）の
 * パレットを作り、各画素を色の番号に置き換える。
 *
 *  ・pixels の要素が 0 の画素は透明色として扱う（hasTransparency = true のとき）
 *  ・5bit×3 のバケットごとに実際の 8bit R/G/B の合計を保持するので、元の色に忠実
 *  ・メディアンカットでは「画素数 × 知覚的な色の広がり」が大きい箱から割る
 *  ・最終的なパレットに対して「知覚重み付き最近傍検索」でマッピングし、色ズレを抑える
 *  ・[ditherStrength] > 0 のときは、透明画素を避けつつ小さな誤差をカットした
 *    サーペンタイン Floyd-Steinberg ディザリングでグラデーションの縞模様を軽減する
 */
class FastColorQuantizer(
    pixels: IntArray,
    hasTransparency: Boolean = false,
    maxColorsLimit: Int = 256,
    ditherStrength: Float = 0f,
    width: Int = pixels.size,
    height: Int = if (pixels.isEmpty()) 0 else 1,
    fixedPalette: IntArray? = null,
    recordQuantizedPixels: Boolean = false
) {
    val palette: IntArray
    val transparentIndex: Int
    val totalPaletteEntries: Int
    val indexedPixels: ByteArray
    val quantizedPixels: IntArray
    val colorDepth: Int

    init {
        val maxColors = if (hasTransparency) minOf(maxColorsLimit, 255).coerceAtLeast(1) else maxColorsLimit.coerceIn(2, 256)
        val nearestCache = IntArray(32768) { -1 }

        if (fixedPalette != null && fixedPalette.isNotEmpty()) {
            palette = fixedPalette
            if (hasTransparency) {
                transparentIndex = fixedPalette.size
                totalPaletteEntries = fixedPalette.size + 1
            } else {
                transparentIndex = -1
                totalPaletteEntries = fixedPalette.size + 1 // GCT のサイズに合わせる
            }
        } else {
            // 1) 5bit×3 に丸めた色のヒストグラムと、実際の 8bit RGB 合計（透明画素 p==0 は除外）
            val hist = IntArray(32768)
            val sumR = IntArray(32768)
            val sumG = IntArray(32768)
            val sumB = IntArray(32768)
            val keyList = IntArray(minOf(32768, pixels.size))
            var m = 0
            var opaqueCount = 0L

            for (p in pixels) {
                if (hasTransparency && p == 0) continue
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val k = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
                if (hist[k] == 0) keyList[m++] = k
                hist[k]++
                sumR[k] += r
                sumG[k] += g
                sumB[k] += b
                opaqueCount++
            }

            val colors: IntArray
            if (m == 0) {
                colors = intArrayOf(RGB_BLACK)
            } else if (m <= maxColors) {
                colors = IntArray(m)
                for (i in 0 until m) {
                    val k = keyList[i]
                    val cnt = hist[k]
                    colors[i] = packRgb(
                        roundDiv(sumR[k].toLong(), cnt.toLong()),
                        roundDiv(sumG[k].toLong(), cnt.toLong()),
                        roundDiv(sumB[k].toLong(), cnt.toLong())
                    )
                    nearestCache[k] = i
                }
            } else {
                val keys = keyList.copyOf(m)
                val start = IntArray(maxColors)
                val end = IntArray(maxColors)
                val pop = LongArray(maxColors)
                val range = IntArray(maxColors)
                var nBoxes = 1
                start[0] = 0
                end[0] = m
                pop[0] = opaqueCount
                range[0] = boxSpread(keys, 0, m)

                while (nBoxes < maxColors) {
                    var bi = -1
                    var best = -1L
                    for (i in 0 until nBoxes) {
                        if (end[i] - start[i] > 1) {
                            val score = pop[i] * max(1, range[i])
                            if (score > best) {
                                best = score
                                bi = i
                            }
                        }
                    }
                    if (bi < 0) break

                    val s = start[bi]
                    val e = end[bi]
                    val channel = dominantChannel(keys, s, e)

                    for (i in s until e) {
                        val k = keys[i]
                        keys[i] = (comp(k, channel) shl 15) or k
                    }
                    java.util.Arrays.sort(keys, s, e)
                    for (i in s until e) keys[i] = keys[i] and 0x7FFF

                    val half = pop[bi] / 2
                    var cum = 0L
                    var mid = s
                    while (mid < e - 1) {
                        cum += hist[keys[mid]]
                        mid++
                        if (cum >= half) break
                    }

                    var leftPop = 0L
                    for (j in s until mid) leftPop += hist[keys[j]]
                    start[nBoxes] = mid
                    end[nBoxes] = e
                    pop[nBoxes] = pop[bi] - leftPop
                    range[nBoxes] = boxSpread(keys, mid, e)
                    end[bi] = mid
                    pop[bi] = leftPop
                    range[bi] = boxSpread(keys, s, mid)
                    nBoxes++
                }

                colors = IntArray(nBoxes)
                for (b in 0 until nBoxes) {
                    var sr = 0L; var sg = 0L; var sb = 0L; var total = 0L
                    for (j in start[b] until end[b]) {
                        val k = keys[j]
                        sr += sumR[k]
                        sg += sumG[k]
                        sb += sumB[k]
                        total += hist[k]
                    }
                    colors[b] = if (total == 0L) {
                        RGB_BLACK
                    } else {
                        packRgb(roundDiv(sr, total), roundDiv(sg, total), roundDiv(sb, total))
                    }
                }
                // メディアンカット時はバケットの箱番号ではなく知覚最近傍検索で割り当てる
            }

            if (hasTransparency) {
                palette = colors
                transparentIndex = colors.size
                totalPaletteEntries = colors.size + 1
            } else {
                palette = if (colors.size >= 2) colors else intArrayOf(colors[0], RGB_WHITE)
                transparentIndex = -1
                totalPaletteEntries = palette.size
            }
        }
        colorDepth = calculateColorDepth(totalPaletteEntries)

        // 2) 各画素を色の番号に置き換え（必要なら量子化後 RGB も記録）
        indexedPixels = ByteArray(pixels.size)
        quantizedPixels = if (recordQuantizedPixels) IntArray(pixels.size) else IntArray(0)
        val clampedDither = ditherStrength.coerceIn(0f, 1f)
        val canDither = clampedDither > 0f && width >= 2 && height >= 2 && width * height == pixels.size

        if (canDither) {
            mapWithThresholdedDither(
                pixels = pixels,
                width = width,
                height = height,
                hasTransparency = hasTransparency,
                ditherStrength = clampedDither,
                nearestCache = nearestCache,
                recordQuantizedPixels = recordQuantizedPixels
            )
        } else {
            val tByte = transparentIndex.toByte()
            for (i in pixels.indices) {
                val p = pixels[i]
                if (hasTransparency && p == 0) {
                    indexedPixels[i] = tByte
                    if (recordQuantizedPixels) quantizedPixels[i] = 0
                } else {
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    val idx = lookupNearest(r, g, b, nearestCache)
                    indexedPixels[i] = idx.toByte()
                    if (recordQuantizedPixels) quantizedPixels[i] = palette[idx]
                }
            }
        }
    }

    private fun lookupNearest(r: Int, g: Int, b: Int, cache: IntArray): Int {
        val k = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
        val cached = cache[k]
        if (cached >= 0) return cached
        val found = findNearestPaletteIndex(r, g, b, palette)
        cache[k] = found
        return found
    }

    /**
     * 透明保護・微小誤差カット付きのサーペンタイン Floyd-Steinberg ディザリング。
     * 透明画素には誤差を拡散せず、平坦部のノイズ（LZW 圧縮率悪化）も抑える。
     */
    private fun mapWithThresholdedDither(
        pixels: IntArray,
        width: Int,
        height: Int,
        hasTransparency: Boolean,
        ditherStrength: Float,
        nearestCache: IntArray,
        recordQuantizedPixels: Boolean
    ) {
        val stride = (width + 2) * 3
        var errCurr = IntArray(stride)
        var errNext = IntArray(stride)
        val tByte = transparentIndex.toByte()
        val strengthScale = (ditherStrength * 256f).roundToInt()

        for (y in 0 until height) {
            val rowOff = y * width
            val nextRowOff = (y + 1) * width
            val leftToRight = (y and 1) == 0
            val startX = if (leftToRight) 0 else width - 1
            val endX = if (leftToRight) width else -1
            val step = if (leftToRight) 1 else -1

            var x = startX
            while (x != endX) {
                val i = rowOff + x
                val p = pixels[i]
                if (hasTransparency && p == 0) {
                    indexedPixels[i] = tByte
                    if (recordQuantizedPixels) quantizedPixels[i] = 0
                    x += step
                    continue
                }

                val eIdx = (x + 1) * 3
                val er = (errCurr[eIdx] shr 4).coerceIn(-MAX_DITHER_ERROR, MAX_DITHER_ERROR)
                val eg = (errCurr[eIdx + 1] shr 4).coerceIn(-MAX_DITHER_ERROR, MAX_DITHER_ERROR)
                val eb = (errCurr[eIdx + 2] shr 4).coerceIn(-MAX_DITHER_ERROR, MAX_DITHER_ERROR)

                val cr = (((p shr 16) and 0xFF) + er).coerceIn(0, 255)
                val cg = (((p shr 8) and 0xFF) + eg).coerceIn(0, 255)
                val cb = ((p and 0xFF) + eb).coerceIn(0, 255)

                val idx = lookupNearest(cr, cg, cb, nearestCache)
                val pc = palette[idx]
                indexedPixels[i] = idx.toByte()
                if (recordQuantizedPixels) quantizedPixels[i] = pc

                val dr = cr - ((pc shr 16) and 0xFF)
                val dg = cg - ((pc shr 8) and 0xFF)
                val db = cb - (pc and 0xFF)

                // 微小誤差はカットして平坦部をクリーン（高圧縮）に保つ
                if (abs(dr) + abs(dg) + abs(db) > DITHER_NOISE_FLOOR) {
                    val sdr = ((dr * strengthScale) shr 8).coerceIn(-MAX_DITHER_ERROR, MAX_DITHER_ERROR)
                    val sdg = ((dg * strengthScale) shr 8).coerceIn(-MAX_DITHER_ERROR, MAX_DITHER_ERROR)
                    val sdb = ((db * strengthScale) shr 8).coerceIn(-MAX_DITHER_ERROR, MAX_DITHER_ERROR)

                    // 進行方向隣の不透明画素へ 7/16
                    val nx = x + step
                    if (nx in 0 until width && (!hasTransparency || pixels[rowOff + nx] != 0)) {
                        val nIdx = (nx + 1) * 3
                        errCurr[nIdx] += sdr * 7
                        errCurr[nIdx + 1] += sdg * 7
                        errCurr[nIdx + 2] += sdb * 7
                    }

                    if (y + 1 < height) {
                        // 後方下 3/16
                        val bx = x - step
                        if (bx in 0 until width && (!hasTransparency || pixels[nextRowOff + bx] != 0)) {
                            val bIdx = (bx + 1) * 3
                            errNext[bIdx] += sdr * 3
                            errNext[bIdx + 1] += sdg * 3
                            errNext[bIdx + 2] += sdb * 3
                        }
                        // 真下 5/16
                        if (!hasTransparency || pixels[nextRowOff + x] != 0) {
                            val dIdx = (x + 1) * 3
                            errNext[dIdx] += sdr * 5
                            errNext[dIdx + 1] += sdg * 5
                            errNext[dIdx + 2] += sdb * 5
                        }
                        // 前方下 1/16
                        if (nx in 0 until width && (!hasTransparency || pixels[nextRowOff + nx] != 0)) {
                            val fIdx = (nx + 1) * 3
                            errNext[fIdx] += sdr
                            errNext[fIdx + 1] += sdg
                            errNext[fIdx + 2] += sdb
                        }
                    }
                }
                x += step
            }

            // 次行の誤差バッファをスワップしてゼロクリア
            val tmp = errCurr
            errCurr = errNext
            errNext = tmp
            java.util.Arrays.fill(errNext, 0)
        }
    }

    private fun dominantChannel(keys: IntArray, s: Int, e: Int): Int {
        var rMin = 31; var rMax = 0
        var gMin = 31; var gMax = 0
        var bMin = 31; var bMax = 0
        for (i in s until e) {
            val k = keys[i]
            val r = k shr 10
            val g = (k shr 5) and 31
            val b = k and 31
            if (r < rMin) rMin = r; if (r > rMax) rMax = r
            if (g < gMin) gMin = g; if (g > gMax) gMax = g
            if (b < bMin) bMin = b; if (b > bMax) bMax = b
        }
        val rr = (rMax - rMin) * 3
        val gr = (gMax - gMin) * 4
        val br = (bMax - bMin) * 2
        return if (gr >= rr && gr >= br) 1 else if (rr >= br) 0 else 2
    }

    private fun boxSpread(keys: IntArray, s: Int, e: Int): Int {
        var rMin = 31; var rMax = 0
        var gMin = 31; var gMax = 0
        var bMin = 31; var bMax = 0
        for (i in s until e) {
            val k = keys[i]
            val r = k shr 10
            val g = (k shr 5) and 31
            val b = k and 31
            if (r < rMin) rMin = r; if (r > rMax) rMax = r
            if (g < gMin) gMin = g; if (g > gMax) gMax = g
            if (b < bMin) bMin = b; if (b > bMax) bMax = b
        }
        val rr = (rMax - rMin) * 3
        val gr = (gMax - gMin) * 4
        val br = (bMax - bMin) * 2
        return max(rr, max(gr, br))
    }

    private fun comp(k: Int, channel: Int): Int = when (channel) {
        0 -> k shr 10
        1 -> (k shr 5) and 31
        else -> k and 31
    }

    private fun roundDiv(sum: Long, count: Long): Int =
        ((sum + count / 2L) / count).toInt().coerceIn(0, 255)

    private fun packRgb(r: Int, g: Int, b: Int): Int =
        -0x1000000 or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun calculateColorDepth(size: Int): Int {
        var depth = 1
        var count = 2
        while (count < size && depth < 8) {
            depth++
            count = count shl 1
        }
        return max(2, depth)
    }

    private companion object {
        const val RGB_BLACK = -0x1000000
        const val RGB_WHITE = -0x1
        const val DITHER_NOISE_FLOOR = 6
        const val MAX_DITHER_ERROR = 32
    }
}

class LzwEncoder(
    private val imgW: Int,
    private val imgH: Int,
    private val pixAry: ByteArray,
    private val initCodeSize: Int,
    private val deferredClear: Boolean = true
) {
    private val remaining = imgW * imgH
    private var curPixel = 0

    private val maxBits = 12
    private val maxMaxCode = 1 shl maxBits
    private val hashSize = 5003

    private val htab = IntArray(hashSize)
    private val codetab = IntArray(hashSize)

    private var curBits = 0
    private var curAccum = 0
    private var nBits = 0

    private val aCount = ByteArray(255)
    private var accumCount = 0

    // 遅延クリア（Deferred Clear）用圧縮率モニタ
    private var bytesEmitted = 0L
    private var dictFullAtPixel = -1
    private var lastCheckPixel = 0
    private var lastCheckBytes = 0L
    private var baselineBytesPerWindow = 0L

    fun encode(os: OutputStream) {
        os.write(initCodeSize)
        compress(initCodeSize + 1, os)
        os.write(0)
    }

    private fun compress(initBits: Int, os: OutputStream) {
        nBits = initBits
        var maxcode = (1 shl nBits) - 1
        val clearCode = 1 shl (initBits - 1)
        val eofCode = clearCode + 1
        var freeEnt = clearCode + 2

        resetCompressionMonitor()
        clearHash()
        output(clearCode, os)

        var ent = nextPixel()
        var c = nextPixel()

        while (c != -1) {
            val fcode = (c shl maxBits) + ent
            var i = (c shl 4) xor ent
            if (i >= hashSize) i -= hashSize

            if (htab[i] == fcode) {
                ent = codetab[i]
                c = nextPixel()
                continue
            } else if (htab[i] >= 0) {
                var disp = hashSize - i
                if (i == 0) disp = 1
                var found = false
                while (true) {
                    i -= disp
                    if (i < 0) i += hashSize
                    if (htab[i] == fcode) {
                        ent = codetab[i]
                        found = true
                        break
                    }
                    if (htab[i] < 0) break
                }
                if (found) {
                    c = nextPixel()
                    continue
                }
            }

            output(ent, os)
            // 符号のビット数を増やすタイミングは「辞書に追加する前」に判定する
            // （追加してから判定すると 1 つ早く増えてしまい、デコーダと食い違って画像が崩れる）
            if (freeEnt > maxcode) {
                nBits++
                maxcode = if (nBits == maxBits) maxMaxCode else (1 shl nBits) - 1
            }
            ent = c
            if (freeEnt < maxMaxCode) {
                codetab[i] = freeEnt++
                htab[i] = fcode
            } else if (!deferredClear || shouldClearDictionary()) {
                clearHash()
                freeEnt = clearCode + 2
                output(clearCode, os)
                nBits = initBits
                maxcode = (1 shl nBits) - 1
                resetCompressionMonitor()
            }

            c = nextPixel()
        }

        output(ent, os)
        if (freeEnt > maxcode) nBits++      // 終了符号は、増えたあとのビット数で書く
        output(eofCode, os)
        // 端数のビットも書き出す（これが無いと最後の 1 バイトが欠ける）
        while (curBits > 0) {
            charOut((curAccum and 0xFF).toByte(), os)
            curAccum = curAccum shr 8
            curBits -= 8
        }
        flushPacket(os)
    }

    private fun resetCompressionMonitor() {
        dictFullAtPixel = -1
        lastCheckPixel = 0
        lastCheckBytes = 0L
        baselineBytesPerWindow = 0L
    }

    /**
     * 辞書が満杯になったあとも圧縮率が維持されている間は Clear Code を送らず維持する。
     * 一定区間ごとにバイト出力を比較し、基準より 12.5% 以上悪化したら辞書をリセットする。
     */
    private fun shouldClearDictionary(): Boolean {
        if (dictFullAtPixel < 0) {
            dictFullAtPixel = curPixel
            lastCheckPixel = curPixel
            lastCheckBytes = bytesEmitted
            return false
        }
        if (curPixel - lastCheckPixel < CHECK_INTERVAL_PIXELS) {
            return false
        }
        val windowBytes = bytesEmitted - lastCheckBytes
        lastCheckPixel = curPixel
        lastCheckBytes = bytesEmitted
        if (baselineBytesPerWindow <= 0L) {
            baselineBytesPerWindow = max(1L, windowBytes)
            return false
        }
        if (windowBytes < baselineBytesPerWindow) {
            baselineBytesPerWindow = max(1L, windowBytes)
            return false
        }
        return windowBytes > baselineBytesPerWindow + baselineBytesPerWindow / 8L
    }

    private fun nextPixel(): Int {
        if (curPixel >= remaining) return -1
        return pixAry[curPixel++].toInt() and 0xFF
    }

    private fun clearHash() {
        java.util.Arrays.fill(htab, -1)
    }

    private fun output(code: Int, os: OutputStream) {
        curAccum = curAccum or (code shl curBits)
        curBits += nBits

        while (curBits >= 8) {
            charOut((curAccum and 0xFF).toByte(), os)
            curAccum = curAccum shr 8
            curBits -= 8
        }
    }

    private fun charOut(c: Byte, os: OutputStream) {
        aCount[accumCount++] = c
        bytesEmitted++
        if (accumCount >= 255) {
            flushPacket(os)
        }
    }

    private fun flushPacket(os: OutputStream) {
        if (accumCount > 0) {
            os.write(accumCount)
            os.write(aCount, 0, accumCount)
            accumCount = 0
        }
    }

    private companion object {
        const val CHECK_INTERVAL_PIXELS = 8192
    }
}
