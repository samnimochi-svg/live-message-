package com.example.gif

import android.graphics.Bitmap
import java.io.OutputStream
import kotlin.math.max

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
    val hasTransparency: Boolean
)

/**
 * 1 コマ分のエンコード結果（Graphic Control Extension を除いた本体）。
 * transparentIndex >= 0 のとき、その番号を透明色として GCE に書き込む。
 */
class EncodedFrame(
    val body: ByteArray,
    val transparentIndex: Int
)

/**
 * 前コマと現在コマを比較し、変化した最小の矩形（差分フレーム）を切り出す。
 * 状態を持つので、必ず 1 本のスレッドから順番どおりに呼ぶ。
 */
class GifDeltaTracker(private val width: Int, private val height: Int) {
    private var prevPixels: IntArray? = null

    /**
     * 現在コマから差分を作る。
     *  ・前コマと完全に同じなら null（フレームを省いて前のコマの表示時間を延ばす）
     *  ・変化があれば最小矩形の [FrameDelta] を返す（[prevPixels] も更新する）
     */
    fun nextDelta(curPixels: IntArray): FrameDelta? {
        val total = width * height
        val prev = prevPixels
        if (prev == null) {
            val copy = IntArray(total)
            for (i in 0 until total) {
                copy[i] = (curPixels[i] and 0x00FFFFFF) or OPAQUE_ALPHA
            }
            prevPixels = copy
            return FrameDelta(0, 0, width, height, copy.copyOf(), hasTransparency = false)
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
                if (cur != prev[idx]) {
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
        // ほぼ全面が変化したコマでは透明色用に 1 色削るメリットがないので、256 色フルで使う
        val useTransparency = unchangedInCrop >= MIN_TRANSPARENT_PIXELS &&
            unchangedInCrop * 100 >= cropSize

        val outPixels = IntArray(cropSize)
        var dst = 0
        for (y in minY..maxY) {
            var src = y * width + minX
            for (x in minX..maxX) {
                val cur = (curPixels[src] and 0x00FFFFFF) or OPAQUE_ALPHA
                val changed = cur != prev[src]
                if (changed) {
                    prev[src] = cur
                    outPixels[dst] = cur
                } else {
                    outPixels[dst] = if (useTransparency) 0 else cur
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
            hasTransparency = useTransparency
        )
    }

    private companion object {
        const val OPAQUE_ALPHA = -0x1000000 // 0xFF000000
        const val MIN_TRANSPARENT_PIXELS = 16
    }
}

/**
 * GIF89a エンコーダ。
 *
 * 画質と滑らかさを保ったまま容量を減らす最適化：
 *  1. フレーム間差分（変化していない画素は透明にして前コマを残す）
 *  2. 最小矩形クロップ（変化がある外接矩形だけを記録）
 *  3. 同一フレーム結合（変化のない連続コマは出力せず前のコマの表示時間を延長）
 *  4. 差分画素だけで専用パレットを生成（最大 255 色＋透明 1 色で画質が向上、色数が少なければ色表と LZW 符号も縮小）
 *  5. 実際の 8bit 値で加重平均した色（四捨五入）＋色幅で重み付けしたメディアンカット
 */
class GifEncoder {
    private var delayMs: Int = 40
    private var repeatCount: Int = 0 // 0 = 無限ループ
    private var headerWritten: Boolean = false
    private var out: OutputStream? = null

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

    /** 画面の大きさとループ設定を書く（最初のコマの前に 1 回だけ） */
    fun begin(w: Int, h: Int) {
        val stream = out ?: return
        if (headerWritten) return
        writeLogicalScreenDescriptor(stream, w, h)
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

    /** 前コマと完全に同一だったとき、直前フレームの表示時間を延ばすだけにする */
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
    fun addFramePixels(pixels: IntArray, w: Int, h: Int, frameDelayMs: Int = delayMs): Boolean {
        if (out == null) return false
        begin(w, h)
        val tracker = deltaTracker ?: GifDeltaTracker(w, h).also { deltaTracker = it }
        val delta = tracker.nextDelta(pixels)
        if (delta == null) {
            addDuplicateDelay(frameDelayMs)
        } else {
            writeEncodedFrame(encodeDeltaFrame(delta), frameDelayMs)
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
        val delayHundredths = (pendingDelayMs / 10).coerceIn(1, MAX_DELAY_HUNDREDTHS)
        writeGraphicControlExtension(stream, delayHundredths, frame.transparentIndex)
        stream.write(frame.body)
        pendingFrame = null
        pendingDelayMs = 0
    }

    private fun writeLogicalScreenDescriptor(os: OutputStream, w: Int, h: Int) {
        writeShort(os, w)
        writeShort(os, h)
        os.write(0x70)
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
         * 差分フレームから 1 コマ分の本体（Image Descriptor + Local Color Table + LZW）を作る。
         * 状態を持たないので、複数スレッドから同時に呼べる。
         */
        fun encodeDeltaFrame(delta: FrameDelta): EncodedFrame {
            val quantizer = FastColorQuantizer(delta.pixels, delta.hasTransparency)
            val palette = quantizer.palette
            val totalEntries = quantizer.totalPaletteEntries
            val est = max(256, delta.width * delta.height / 4 + totalEntries * 3 + 128)
            val sink = FastByteSink(est)

            writeImageDescriptor(sink, delta.left, delta.top, delta.width, delta.height, totalEntries)
            writeColorTable(sink, palette, totalEntries)

            val lzw = LzwEncoder(delta.width, delta.height, quantizer.indexedPixels, quantizer.colorDepth)
            lzw.encode(sink)
            return EncodedFrame(sink.toByteArray(), quantizer.transparentIndex)
        }

        /**
         * 1 コマ分（GCE + 画像の範囲 + 色表 + 圧縮データ）のバイト列を作る（互換用・フルフレーム）。
         * 状態を持たないので、複数スレッドから同時に呼んでよい。
         */
        fun encodeFrameData(pixels: IntArray, w: Int, h: Int, delayMs: Int): ByteArray {
            val opaque = IntArray(w * h) { (pixels[it] and 0x00FFFFFF) or -0x1000000 }
            val encoded = encodeDeltaFrame(FrameDelta(0, 0, w, h, opaque, hasTransparency = false))
            val sink = FastByteSink(encoded.body.size + 16)
            val delayHundredths = (delayMs / 10).coerceIn(1, MAX_DELAY_HUNDREDTHS)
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
            totalPaletteEntries: Int
        ) {
            os.write(0x2C)
            writeShort(os, left)
            writeShort(os, top)
            writeShort(os, w)
            writeShort(os, h)
            val sizeCode = calculateTableSizeCode(totalPaletteEntries)
            os.write(0x80 or sizeCode)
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
 * 1 フレーム（または差分領域）の画素から最大 256 色（透明ありのときは 255 色＋透明 1 色）の
 * パレットを作り、各画素を色の番号に置き換える。
 *
 *  ・pixels の要素が 0 の画素は透明色として扱う（hasTransparency = true のとき）
 *  ・5bit×3 のバケットごとに実際の 8bit R/G/B の合計を保持するので、元の色に忠実
 *  ・メディアンカットでは「画素数 × 知覚的な色の広がり」が大きい箱から割るので、
 *    単調な背景に色数を奪われず、ネオンやグラデーションの発色が良くなる
 */
class FastColorQuantizer(pixels: IntArray, hasTransparency: Boolean = false) {
    val palette: IntArray
    val transparentIndex: Int
    val totalPaletteEntries: Int
    val indexedPixels: ByteArray
    val colorDepth: Int

    init {
        val maxColors = if (hasTransparency) 255 else 256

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

        val keyToIndex = IntArray(32768)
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
                keyToIndex[k] = i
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
                    keyToIndex[k] = b
                }
                colors[b] = if (total == 0L) {
                    RGB_BLACK
                } else {
                    packRgb(roundDiv(sr, total), roundDiv(sg, total), roundDiv(sb, total))
                }
            }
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
        colorDepth = calculateColorDepth(totalPaletteEntries)

        // 2) 各画素を色の番号に置き換え
        indexedPixels = ByteArray(pixels.size)
        if (hasTransparency) {
            val tByte = transparentIndex.toByte()
            for (i in pixels.indices) {
                val p = pixels[i]
                indexedPixels[i] = if (p == 0) tByte else keyToIndex[keyOf(p)].toByte()
            }
        } else {
            for (i in pixels.indices) {
                indexedPixels[i] = keyToIndex[keyOf(pixels[i])].toByte()
            }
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

    private fun keyOf(p: Int): Int =
        (((p shr 16) and 0xFF) shr 3 shl 10) or (((p shr 8) and 0xFF) shr 3 shl 5) or ((p and 0xFF) shr 3)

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
    }
}

class LzwEncoder(
    private val imgW: Int,
    private val imgH: Int,
    private val pixAry: ByteArray,
    private val initCodeSize: Int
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
            } else {
                clearHash()
                freeEnt = clearCode + 2
                output(clearCode, os)
                nBits = initBits
                maxcode = (1 shl nBits) - 1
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
}
