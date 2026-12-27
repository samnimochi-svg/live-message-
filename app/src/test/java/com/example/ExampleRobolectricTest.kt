package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.example.gif.GifEncoder
import com.example.model.PenType
import com.example.model.StrokePoint
import com.example.viewmodel.LiveMessageViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

    @Test
    fun `read string from context verifies app name`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("LIVE MESSAGE β", appName)
    }

    @Test
    fun `viewModel stroke addition undo redo and clear work correctly`() {
        val application = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = LiveMessageViewModel(application)

        // Initial state
        assertEquals(0, viewModel.uiState.value.strokes.size)

        // Draw a stroke
        viewModel.selectPen(PenType.NEON)
        viewModel.startStroke(10f, 20f)
        viewModel.appendStrokePoint(15f, 25f)
        viewModel.appendStrokePoint(20f, 30f)
        viewModel.finishStroke()

        assertEquals(1, viewModel.uiState.value.strokes.size)
        val stroke = viewModel.uiState.value.strokes.first()
        assertEquals(PenType.NEON, stroke.penType)
        assertEquals(3, stroke.points.size)

        // Undo
        viewModel.undo()
        assertEquals(0, viewModel.uiState.value.strokes.size)
        assertEquals(1, viewModel.uiState.value.redoStack.size)

        // Redo
        viewModel.redo()
        assertEquals(1, viewModel.uiState.value.strokes.size)
        assertEquals(0, viewModel.uiState.value.redoStack.size)

        // Clear
        viewModel.clearCanvas()
        assertEquals(0, viewModel.uiState.value.strokes.size)
        assertEquals(0, viewModel.uiState.value.redoStack.size)
    }

    @Test
    fun `gifEncoder produces valid GIF89a header and trailer`() {
        val encoder = GifEncoder()
        val out = ByteArrayOutputStream()
        encoder.setDelay(60)
        encoder.setRepeat(0)

        val started = encoder.start(out)
        assertTrue(started)

        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val added = encoder.addFrame(bmp)
        assertTrue(added)

        val finished = encoder.finish()
        assertTrue(finished)

        val bytes = out.toByteArray()
        assertTrue(bytes.size > 20)

        // Check GIF89a header
        val header = String(bytes.sliceArray(0..5))
        assertEquals("GIF89a", header)

        // Check GIF trailer 0x3B
        val lastByte = bytes.last().toInt() and 0xFF
        assertEquals(0x3B, lastByte)
    }

    @Test
    fun `mainActivity launches successfully`() {
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertNotNull(activity)
            }
        }
    }
}
