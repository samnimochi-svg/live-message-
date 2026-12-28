package com.example

import com.example.gif.FastColorQuantizer
import com.example.gif.FrameDelta
import com.example.gif.GifDeltaTracker
import com.example.gif.GifEncodeOptions
import com.example.gif.GifEncoder
import com.example.gif.GifQuality
import com.example.gif.LzwEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random
import kotlin.math.abs

class GifEncoderOptimizationTest {

    private class ParsedFrame(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val delayHundredths: Int,
        val disposal: Int,
        val transparentIndex: Int,
        val colorTable: IntArray,
        val hasLocalColorTable: Boolean,
        val pixels: ByteArray
    )

    private data class ParsedGif(
        val width: Int,
        val height: Int,
        val hasGlobalColorTable: Boolean,
        val globalColorTable: IntArray?,
        val frames: List<ParsedFrame>
    )

    private fun parseGif(bytes: ByteArray, expectNoGct: Boolean = true): ParsedGif {
        var pos = 0
        val header = String(bytes, pos, 6)
        assertEquals("GIF89a", header)
        pos += 6

        fun u8() = bytes[pos++].toInt() and 0xFF
        fun u16(): Int {
            val lo = u8()
            val hi = u8()
            return lo or (hi shl 8)
        }

        val w = u16()
        val h = u16()
        val packed = u8()
        u8(); u8() // bg, aspect
        val hasGct = (packed and 0x80) != 0
        if (expectNoGct) {
            assertEquals("Global color table expected disabled", 0, packed and 0x80)
        }
        val globalTable: IntArray? = if (hasGct) {
            val gctSize = 1 shl ((packed and 0x07) + 1)
            IntArray(gctSize) {
                val r = u8()
                val g = u8()
                val b = u8()
                -0x1000000 or (r shl 16) or (g shl 8) or b
            }
        } else {
            null
        }

        val frames = mutableListOf<ParsedFrame>()
        var pendingDelay = 0
        var pendingDisposal = 0
        var pendingTransparent = -1

        while (pos < bytes.size) {
            val block = u8()
            when (block) {
                0x21 -> { // Extension
                    val label = u8()
                    if (label == 0xF9) { // GCE
                        val size = u8()
                        assertEquals(4, size)
                        val gcePacked = u8()
                        pendingDisposal = (gcePacked shr 2) and 0x07
                        val hasTrans = (gcePacked and 0x01) != 0
                        pendingDelay = u16()
                        val tIdx = u8()
                        pendingTransparent = if (hasTrans) tIdx else -1
                        assertEquals(0, u8())
                    } else {
                        while (true) {
                            val subSize = u8()
                            if (subSize == 0) break
                            pos += subSize
                        }
                    }
                }
                0x2C -> { // Image Descriptor
                    val left = u16()
                    val top = u16()
                    val fw = u16()
                    val fh = u16()
                    assertTrue("left+fw <= w", left + fw <= w)
                    assertTrue("top+fh <= h", top + fh <= h)
                    assertTrue("fw >= 1 && fh >= 1", fw >= 1 && fh >= 1)

                    val imgPacked = u8()
                    val hasLct = (imgPacked and 0x80) != 0
                    val table: IntArray = if (hasLct) {
                        val tableSize = 1 shl ((imgPacked and 0x07) + 1)
                        IntArray(tableSize) {
                            val r = u8()
                            val g = u8()
                            val b = u8()
                            -0x1000000 or (r shl 16) or (g shl 8) or b
                        }
                    } else {
                        checkNotNull(globalTable) { "Frame has no LCT and GIF has no GCT" }
                    }
                    if (pendingTransparent >= 0) {
                        assertTrue(
                            "transparentIndex ($pendingTransparent) must be < tableSize (${table.size})",
                            pendingTransparent < table.size
                        )
                    }

                    val minCodeSize = u8()
                    assertTrue("minCodeSize >= 2", minCodeSize >= 2)
                    val compressed = ByteArrayOutputStream()
                    while (true) {
                        val subSize = u8()
                        if (subSize == 0) break
                        compressed.write(bytes, pos, subSize)
                        pos += subSize
                    }
                    val decoded = decodeLzw(compressed.toByteArray(), minCodeSize, fw * fh)
                    frames.add(
                        ParsedFrame(
                            left, top, fw, fh,
                            pendingDelay, pendingDisposal, pendingTransparent,
                            table, hasLct, decoded
                        )
                    )
                    pendingDelay = 0
                    pendingDisposal = 0
                    pendingTransparent = -1
                }
                0x3B -> return ParsedGif(w, h, hasGct, globalTable, frames)
                else -> throw AssertionError("Unexpected GIF block 0x${block.toString(16)} at $pos")
            }
        }
        throw AssertionError("Missing GIF trailer 0x3B")
    }

    private fun decodeLzw(data: ByteArray, minCodeSize: Int, expectedPixels: Int): ByteArray {
        val clearCode = 1 shl minCodeSize
        val eofCode = clearCode + 1
        var codeSize = minCodeSize + 1
        var nextCode = eofCode + 1

        var bitPos = 0
        fun readCode(): Int {
            var code = 0
            for (i in 0 until codeSize) {
                val byteIdx = bitPos shr 3
                if (byteIdx >= data.size) return eofCode
                val bit = (data[byteIdx].toInt() shr (bitPos and 7)) and 1
                code = code or (bit shl i)
                bitPos++
            }
            return code
        }

        val dict = Array<ByteArray?>(4096) { null }
        fun resetDict() {
            for (i in 0 until clearCode) dict[i] = byteArrayOf(i.toByte())
            for (i in clearCode until 4096) dict[i] = null
            codeSize = minCodeSize + 1
            nextCode = eofCode + 1
        }
        resetDict()

        val out = ByteArrayOutputStream(expectedPixels)
        var prev: ByteArray? = null
        while (true) {
            val code = readCode()
            if (code == clearCode) {
                resetDict()
                prev = null
                continue
            }
            if (code == eofCode) break
            val entry = when {
                code < nextCode && dict[code] != null -> dict[code]!!
                code == nextCode && prev != null -> prev + prev[0]
                else -> throw AssertionError("Invalid LZW code $code (next=$nextCode)")
            }
            out.write(entry)
            if (prev != null && nextCode < 4096) {
                dict[nextCode++] = prev + entry[0]
                if (nextCode == (1 shl codeSize) && codeSize < 12) {
                    codeSize++
                }
            }
            prev = entry
        }
        val result = out.toByteArray()
        assertEquals("Decoded pixel count mismatch", expectedPixels, result.size)
        return result
    }

    private fun maxChannelDiff(a: Int, b: Int): Int {
        val dr = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF))
        val dg = abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))
        val db = abs((a and 0xFF) - (b and 0xFF))
        return maxOf(dr, maxOf(dg, db))
    }

    @Test
    fun `delta optimization dramatically shrinks GIF size while preserving exact frames and timing`() {
        val w = 200
        val h = 200
        // Rich gradient background mimicking a photo/sunset background
        val bg = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val r = (x * 255) / w
            val g = (y * 200) / h
            val b = ((x + y) * 180) / (w + h)
            -0x1000000 or (r shl 16) or (g shl 8) or b
        }

        val frames = mutableListOf<IntArray>()
        // 15 frames: small neon dot moving across gradient, plus 3 duplicate hold frames
        for (f in 0 until 12) {
            val cur = bg.copyOf()
            val cx = 20 + f * 12
            val cy = 30 + f * 8
            for (dy in -6..6) {
                for (dx in -6..6) {
                    if (dx * dx + dy * dy <= 36) {
                        cur[(cy + dy) * w + (cx + dx)] = 0xFFFF69B4.toInt()
                    }
                }
            }
            frames.add(cur)
        }
        // Duplicate the last frame 3 times (hold at the end)
        repeat(3) { frames.add(frames.last().copyOf()) }

        // Encode with new delta optimizer
        val optOut = ByteArrayOutputStream()
        val optEncoder = GifEncoder()
        optEncoder.setDelay(40)
        optEncoder.setRepeat(0)
        assertTrue(optEncoder.start(optOut))
        for (frame in frames) {
            assertTrue(optEncoder.addFramePixels(frame, w, h, 40))
        }
        assertTrue(optEncoder.finish())
        val optBytes = optOut.toByteArray()

        // Encode baseline full frames (no delta, no dup merge)
        val baseOut = ByteArrayOutputStream()
        val baseEncoder = GifEncoder()
        baseEncoder.setDelay(40)
        baseEncoder.setRepeat(0)
        assertTrue(baseEncoder.start(baseOut))
        baseEncoder.begin(w, h)
        for (frame in frames) {
            baseEncoder.writeFrame(GifEncoder.encodeFrameData(frame, w, h, 40))
        }
        assertTrue(baseEncoder.finish())
        val baseBytes = baseOut.toByteArray()

        println("GIF size baseline=${baseBytes.size}B optimized=${optBytes.size}B (${optBytes.size * 100 / baseBytes.size}%)")
        assertTrue(
            "Expected significant size reduction, base=${baseBytes.size}, opt=${optBytes.size}",
            optBytes.size < baseBytes.size / 3
        )

        val parsed = parseGif(optBytes)
        // 12 distinct frames (3 duplicate frames merged into last frame's delay)
        assertEquals(12, parsed.frames.size)
        val totalDelayHundredths = parsed.frames.sumOf { it.delayHundredths }
        assertEquals(15 * 4, totalDelayHundredths) // 15 * 40ms = 600ms = 60 hundredths
        assertEquals(4 * 4, parsed.frames.last().delayHundredths) // 160ms hold

        // Verify delta frames are tightly cropped
        for (i in 1 until parsed.frames.size) {
            val pf = parsed.frames[i]
            assertTrue("Delta frame $i should be cropped smaller than full canvas", pf.width < w && pf.height < h)
            assertEquals("Disposal method 1 expected", 1, pf.disposal)
            assertTrue("Delta frame $i should use transparency", pf.transparentIndex >= 0)
        }

        // Verify decoded canvas matches original pixels visually
        val canvas = IntArray(w * h)
        for ((fi, pf) in parsed.frames.withIndex()) {
            for (y in 0 until pf.height) {
                for (x in 0 until pf.width) {
                    val idx = pf.pixels[y * pf.width + x].toInt() and 0xFF
                    if (idx != pf.transparentIndex) {
                        canvas[(pf.top + y) * w + (pf.left + x)] = pf.colorTable[idx]
                    }
                }
            }
            val expected = frames[fi]
            var worstDiff = 0
            for (i in expected.indices) {
                val d = maxChannelDiff(canvas[i], expected[i])
                if (d > worstDiff) worstDiff = d
            }
            assertTrue("Frame $fi worst channel diff=$worstDiff too large", worstDiff <= 24)
        }
    }

    @Test
    fun `exact 8bit colors are preserved for solid dark background and neon pen`() {
        val w = 64
        val h = 64
        val dark = 0xFF12131C.toInt() // Default app background (previously shifted to #101018)
        val pink = 0xFFFF69B4.toInt()
        val f0 = IntArray(w * h) { dark }
        val f1 = f0.copyOf().also { it[32 * w + 32] = pink; it[32 * w + 33] = pink }

        val out = ByteArrayOutputStream()
        val encoder = GifEncoder()
        encoder.setDelay(40)
        assertTrue(encoder.start(out))
        assertTrue(encoder.addFramePixels(f0, w, h, 40))
        assertTrue(encoder.addFramePixels(f1, w, h, 40))
        assertTrue(encoder.finish())

        val parsed = parseGif(out.toByteArray())
        assertEquals(2, parsed.frames.size)
        // Frame 0 exact dark color
        val bgColor = parsed.frames[0].colorTable[parsed.frames[0].pixels[0].toInt() and 0xFF]
        assertEquals(dark, bgColor)
        // Frame 1 cropped strictly to the 2x1 changed region with NO wasted transparency
        val pf1 = parsed.frames[1]
        assertEquals(32, pf1.left)
        assertEquals(32, pf1.top)
        assertEquals(2, pf1.width)
        assertEquals(1, pf1.height)
        assertEquals(pink, pf1.colorTable[pf1.pixels[0].toInt() and 0xFF])
    }

    @Test
    fun `all identical frames collapse into a single frame with full duration`() {
        val w = 32
        val h = 32
        val frame = IntArray(w * h) { 0xFF12131C.toInt() }

        val out = ByteArrayOutputStream()
        val encoder = GifEncoder()
        encoder.setDelay(40)
        assertTrue(encoder.start(out))
        repeat(10) {
            assertTrue(encoder.addFramePixels(frame, w, h, 40))
        }
        assertTrue(encoder.finish())

        val parsed = parseGif(out.toByteArray())
        assertEquals(1, parsed.frames.size)
        assertEquals(40, parsed.frames[0].delayHundredths) // 10 * 40ms = 400ms
    }

    @Test
    fun `full screen frame change encodes cleanly without transparency overhead`() {
        val w = 40
        val h = 40
        val f0 = IntArray(w * h) { 0xFF102030.toInt() }
        val f1 = IntArray(w * h) { 0xFFA0B0C0.toInt() }

        val out = ByteArrayOutputStream()
        val encoder = GifEncoder()
        encoder.setDelay(40)
        assertTrue(encoder.start(out))
        assertTrue(encoder.addFramePixels(f0, w, h, 40))
        assertTrue(encoder.addFramePixels(f1, w, h, 40))
        assertTrue(encoder.finish())

        val parsed = parseGif(out.toByteArray())
        assertEquals(2, parsed.frames.size)
        assertEquals(-1, parsed.frames[1].transparentIndex)
        assertEquals(0xFFA0B0C0.toInt(), parsed.frames[1].colorTable[parsed.frames[1].pixels[0].toInt() and 0xFF])
    }

    @Test
    fun `noise delta thresholding suppresses small video grain while capturing real strokes`() {
        val w = 100
        val h = 100
        val rng = Random(42)
        val base = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            -0x1000000 or ((x * 2) shl 16) or ((y * 2) shl 8) or 120
        }
        // Subtle +-1..2 RGB noise across whole frame (simulates H.264/video background grain)
        val noisy = IntArray(w * h) { i ->
            val c = base[i]
            val r = (((c shr 16) and 0xFF) + rng.nextInt(3) - 1).coerceIn(0, 255)
            val g = (((c shr 8) and 0xFF) + rng.nextInt(3) - 1).coerceIn(0, 255)
            val b = ((c and 0xFF) + rng.nextInt(3) - 1).coerceIn(0, 255)
            -0x1000000 or (r shl 16) or (g shl 8) or b
        }
        // Real stroke change must still be detected
        val withStroke = noisy.copyOf().also {
            it[50 * w + 50] = 0xFFFF2A85.toInt()
            it[50 * w + 51] = 0xFFFF2A85.toInt()
        }

        val trackerLossless = GifDeltaTracker(w, h, noiseThreshold = 0)
        assertTrue(trackerLossless.nextDelta(base) != null)
        assertTrue("Lossless tracker should detect noise", trackerLossless.nextDelta(noisy) != null)

        val trackerBalanced = GifDeltaTracker(w, h, noiseThreshold = GifQuality.BALANCED.noiseThreshold)
        assertTrue(trackerBalanced.nextDelta(base) != null)
        assertNull("Balanced noise threshold should suppress +-1 grain", trackerBalanced.nextDelta(noisy))

        val strokeDelta = trackerBalanced.nextDelta(withStroke)
        assertTrue("Real stroke must not be suppressed", strokeDelta != null)
        assertEquals(2, strokeDelta!!.width)
        assertEquals(1, strokeDelta.height)
    }

    @Test
    fun `quantized feedback tracking prevents redundant redraws of unchanged source pixels`() {
        val w = 32
        val h = 32
        val tracker = GifDeltaTracker(w, h, noiseThreshold = 0)
        val frame0 = IntArray(w * h) { 0xFF123456.toInt() }
        val delta0 = tracker.nextDeltaForFeedback(frame0)!!
        // Simulate quantized output shifted slightly from source (#103050 vs #123456)
        val quantized0 = IntArray(w * h) { 0xFF103050.toInt() }
        tracker.commitQuantized(delta0, frame0, quantized0)

        // Identical source frame must return null (no redundant redraw/flicker!)
        assertNull(tracker.nextDeltaForFeedback(frame0))

        // Frame whose pixel already equals the quantized output color also stays transparent!
        val alreadyDisplayed = IntArray(w * h) { 0xFF103050.toInt() }
        assertNull(tracker.nextDeltaForFeedback(alreadyDisplayed))
    }

    @Test
    fun `nearest color mapping and thresholded dithering preserve transparency and gradient accuracy`() {
        val w = 128
        val h = 128
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            // Leave a cross-shaped transparent hole in the middle
            if (x in 56..72 && y in 56..72) {
                0
            } else {
                val r = (x * 255) / (w - 1)
                val g = (y * 255) / (h - 1)
                val b = ((x + y) * 180) / (w + h)
                -0x1000000 or (r shl 16) or (g shl 8) or b
            }
        }

        val qNoDither = FastColorQuantizer(
            pixels = pixels,
            hasTransparency = true,
            maxColorsLimit = 64,
            ditherStrength = 0f,
            width = w,
            height = h,
            recordQuantizedPixels = true
        )
        val qDither = FastColorQuantizer(
            pixels = pixels,
            hasTransparency = true,
            maxColorsLimit = 64,
            ditherStrength = 0.85f,
            width = w,
            height = h,
            recordQuantizedPixels = true
        )

        // Every transparent pixel must stay exactly transparent (index == transparentIndex, quantized == 0)
        for (i in pixels.indices) {
            if (pixels[i] == 0) {
                assertEquals(qDither.transparentIndex, qDither.indexedPixels[i].toInt() and 0xFF)
                assertEquals(0, qDither.quantizedPixels[i])
            }
        }

        // Verify average RGB error with nearest-color lookup stays very small even at 64 colors
        var totalErr = 0L
        var opaqueCount = 0L
        for (i in pixels.indices) {
            if (pixels[i] == 0) continue
            totalErr += maxChannelDiff(pixels[i], qNoDither.quantizedPixels[i])
            opaqueCount++
        }
        val avgErr = totalErr.toDouble() / opaqueCount.toDouble()
        assertTrue("Expected low average channel error ($avgErr) with nearest-color lookup", avgErr < 14.0)

        // Dithered GIF frame round-trips cleanly
        val out = ByteArrayOutputStream()
        val enc = GifEncoder()
        enc.setDelay(30)
        assertTrue(enc.start(out))
        enc.begin(w, h)
        val d = FrameDelta(0, 0, w, h, pixels, hasTransparency = true)
        val encoded = GifEncoder.encodeDeltaFrame(d, GifEncodeOptions(maxColors = 64, ditherStrength = 0.85f))
        enc.writeEncodedFrame(encoded, 30)
        assertTrue(enc.finish())

        val parsed = parseGif(out.toByteArray())
        assertEquals(1, parsed.frames.size)
        assertEquals(3, parsed.frames[0].delayHundredths) // 30ms -> 3/100s
        for (i in pixels.indices) {
            if (pixels[i] == 0) {
                assertEquals(parsed.frames[0].transparentIndex, parsed.frames[0].pixels[i].toInt() and 0xFF)
            }
        }
    }

    @Test
    fun `deferred LZW clear decodes accurately on large complex image exceeding 4096 codes`() {
        val w = 240
        val h = 180
        val rng = Random(1234)
        // High-entropy indexed image with 256 colors to force dictionary saturation (> 4096 codes)
        val indexed = ByteArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if (y < h / 2) {
                // Repeating textured pattern where keeping a warm dictionary shines
                (((x * 7 + y * 13) xor (x and y)) and 0xFF).toByte()
            } else {
                // Sudden regime shift (high entropy) to exercise deferred clear check
                rng.nextInt(256).toByte()
            }
        }

        val deferredOut = ByteArrayOutputStream()
        LzwEncoder(w, h, indexed, initCodeSize = 8, deferredClear = true).encode(deferredOut)
        val deferredBytes = deferredOut.toByteArray()

        val eagerOut = ByteArrayOutputStream()
        LzwEncoder(w, h, indexed, initCodeSize = 8, deferredClear = false).encode(eagerOut)
        val eagerBytes = eagerOut.toByteArray()

        // Strip initCodeSize byte and sub-blocks for decoding verification
        fun stripSubBlocks(raw: ByteArray): Pair<Int, ByteArray> {
            val minCode = raw[0].toInt() and 0xFF
            val buf = ByteArrayOutputStream()
            var p = 1
            while (p < raw.size) {
                val sz = raw[p++].toInt() and 0xFF
                if (sz == 0) break
                buf.write(raw, p, sz)
                p += sz
            }
            return minCode to buf.toByteArray()
        }

        val (minCode, stream) = stripSubBlocks(deferredBytes)
        val decoded = decodeLzw(stream, minCode, w * h)
        assertTrue("Deferred LZW must decode identically to input", indexed.contentEquals(decoded))
        println("LZW bytes eager=${eagerBytes.size} deferred=${deferredBytes.size}")
        assertTrue(
            "Deferred LZW should not bloat noticeably (eager=${eagerBytes.size}, deferred=${deferredBytes.size})",
            deferredBytes.size <= eagerBytes.size + eagerBytes.size / 20
        )
    }

    @Test
    fun `global color table omits per-frame LCT when colors match and falls back when new color appears`() {
        val w = 120
        val h = 120
        // Rich gradient background (many colors -> LCT would cost 768 bytes)
        val bg = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val r = (x * 255) / (w - 1)
            val g = (y * 200) / (h - 1)
            val b = ((x + y) * 180) / (w + h)
            -0x1000000 or (r shl 16) or (g shl 8) or b
        }
        // Frame 1: small patch swaps two existing background colors -> fits GCT!
        val f1 = bg.copyOf()
        for (y in 20..50) {
            for (x in 20..50) {
                f1[y * w + x] = bg[(y + 30) * w + (x + 30)]
            }
        }
        // Frame 2: introduces vivid neon green/magenta far from warm gradient -> falls back to LCT
        val f2 = f1.copyOf()
        for (y in 60..70) {
            for (x in 60..70) {
                f2[y * w + x] = 0xFF00FF66.toInt()
            }
        }

        val gct = GifEncoder.buildGlobalPalette(bg, maxColors = 255)
        val opts = GifEncodeOptions.fromQuality(GifQuality.BALANCED)
        val tracker = GifDeltaTracker(w, h, noiseThreshold = 0)

        val out = ByteArrayOutputStream()
        val enc = GifEncoder()
        enc.setDelay(30)
        assertTrue(enc.start(out))
        enc.begin(w, h, gct)

        for (frame in listOf(bg, f1, f2)) {
            val delta = tracker.nextDeltaForFeedback(frame)!!
            val encoded = GifEncoder.encodeDeltaFrameWithFeedback(delta, opts, fixedPalette = gct)
            tracker.commitQuantized(delta, frame, encoded.quantizedPixels)
            enc.writeEncodedFrame(encoded.frame, 30)
        }
        assertTrue(enc.finish())

        val parsed = parseGif(out.toByteArray(), expectNoGct = false)
        assertTrue("Expected GCT enabled", parsed.hasGlobalColorTable)
        assertEquals(3, parsed.frames.size)
        assertFalse("Frame 0 should reuse GCT without LCT", parsed.frames[0].hasLocalColorTable)
        assertFalse("Frame 1 matching gradient should reuse GCT without LCT", parsed.frames[1].hasLocalColorTable)
        assertTrue("Frame 2 with brand-new neon color should fall back to LCT", parsed.frames[2].hasLocalColorTable)
        // Verify neon pixel decoded accurately in frame 2
        val canvas = IntArray(w * h)
        for (pf in parsed.frames) {
            for (y in 0 until pf.height) {
                for (x in 0 until pf.width) {
                    val idx = pf.pixels[y * pf.width + x].toInt() and 0xFF
                    if (idx != pf.transparentIndex) {
                        canvas[(pf.top + y) * w + (pf.left + x)] = pf.colorTable[idx]
                    }
                }
            }
        }
        assertTrue(
            "Neon green pixel should be accurate after LCT fallback",
            maxChannelDiff(0xFF00FF66.toInt(), canvas[65 * w + 65]) <= 8
        )
    }

    @Test
    fun `gif quality presets all support 30 seconds and balanced or high run at 30ms`() {
        for (q in GifQuality.values()) {
            assertTrue(
                "Preset $q must cover at least 30s (${q.maxFrames * q.frameDelayMs}ms)",
                q.maxFrames * q.frameDelayMs >= 30_000
            )
            assertEquals("Delay should align cleanly to 10ms GIF units", 0, q.frameDelayMs % 10)
        }
        assertEquals(30, GifQuality.BALANCED.frameDelayMs)
        assertEquals(30, GifQuality.HIGH.frameDelayMs)
        assertEquals(1000, GifQuality.BALANCED.maxFrames)
        assertEquals(1000, GifQuality.HIGH.maxFrames)
        assertEquals(0, GifQuality.HIGH.noiseThreshold)
        assertTrue(GifQuality.LITE.noiseThreshold > GifQuality.BALANCED.noiseThreshold)
        assertTrue(GifQuality.LITE.maxColors < GifQuality.BALANCED.maxColors)
    }
}
