package com.example

import com.example.model.CanvasAspectRatio
import com.example.model.LiveTiming
import com.example.model.PenType
import com.example.model.StrokePoint
import com.example.video.ExportFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure JVM unit tests for InkMotion core models and logic.
 * These execute locally on host machine and in CI/CD without requiring an Android emulator or SDK download.
 */
class ExampleUnitTest {

    @Test
    fun `penType contains expected 12 pens and valid configurations`() {
        assertEquals(12, PenType.entries.size)
        for (pen in PenType.entries) {
            assertTrue("nameRes should be valid for ${pen.name}", pen.nameRes != 0)
            assertTrue("descriptionRes should be valid for ${pen.name}", pen.descriptionRes != 0)
            assertTrue("tailMs should be non-negative for ${pen.name}", pen.tailMs >= 0L)
        }
    }

    @Test
    fun `canvasAspectRatio provides correct aspect ratios and labels`() {
        assertEquals(4, CanvasAspectRatio.entries.size)
        assertEquals(1.0f, CanvasAspectRatio.SQUARE_1_1.ratio, 0.001f)
        assertEquals(9f / 16f, CanvasAspectRatio.PORTRAIT_9_16.ratio, 0.001f)
        assertEquals(16f / 9f, CanvasAspectRatio.LANDSCAPE_16_9.ratio, 0.001f)
        assertEquals(4f / 3f, CanvasAspectRatio.STANDARD_4_3.ratio, 0.001f)
    }

    @Test
    fun `liveTiming constants are configured correctly`() {
        assertEquals(30000L, LiveTiming.MAX_RECORD_MS)
        assertEquals(15000L, LiveTiming.DEFAULT_VIDEO_CLIP_MS)
        assertEquals(listOf(3, 5, 10, 15, 20, 30), LiveTiming.RECORD_LIMIT_PRESETS_SEC)
        assertEquals(350L, LiveTiming.IDLE_GAP_MS)
        assertEquals(380f, LiveTiming.REF_WIDTH_PX, 0.001f)
    }

    @Test
    fun `exportFormat supports GIF and MP4 with correct mime types`() {
        assertEquals("image/gif", ExportFormat.GIF.mime)
        assertEquals("video/mp4", ExportFormat.MP4.mime)
        assertEquals("gif", ExportFormat.GIF.extension)
        assertEquals("mp4", ExportFormat.MP4.extension)
    }

    @Test
    fun `straight line 45-degree snap calculation works correctly`() {
        val step = (Math.PI / 4.0).toFloat()
        val angleNear45 = 0.80f
        val nearest = (angleNear45 / step).roundToInt() * step
        assertEquals(step, nearest, 0.001f)
        assertTrue(abs(angleNear45 - nearest) <= 0.1222f)
    }

    @Test
    fun `strokePoint holds accurate coordinates and timestamp`() {
        val point = StrokePoint(0.25f, 0.75f, 1500L, 0.8f)
        assertEquals(0.25f, point.x, 0.0001f)
        assertEquals(0.75f, point.y, 0.0001f)
        assertEquals(1500L, point.timestampMs)
        assertEquals(0.8f, point.pressure, 0.0001f)
    }
}
