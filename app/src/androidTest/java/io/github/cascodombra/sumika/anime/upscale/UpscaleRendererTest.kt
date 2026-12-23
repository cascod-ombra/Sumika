package io.github.cascodombra.sumika.anime.upscale

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.media.ImageWriter
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The GPU stage on a real OpenGL driver: a known frame goes in, what comes out is read back. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class UpscaleRendererTest {
    private val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
    @Volatile private var failure: UpscaleLevel? = null
    private val renderer = UpscaleRenderer(assets, askedSoFar = { 0 }, onFailed = { failure = it }, onTooSlow = {})
    private val shown = LinkedBlockingQueue<Bitmap>()
    private val thread = HandlerThread("reader").apply { start() }
    private var reader: ImageReader? = null
    private var writer: ImageWriter? = null

    @After fun close() {
        writer?.close()
        renderer.detach()
        renderer.release()
        reader?.close()
        thread.quitSafely()
    }

    private fun window(width: Int, height: Int) {
        reader?.close()
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ r -> r.acquireNextImage()?.use { shown += it.bitmap() } }, Handler(thread.looper))
        }
        renderer.attach(reader!!.surface, width, height)
    }

    private fun Image.bitmap(): Bitmap {
        val p = planes[0]
        val wide = Bitmap.createBitmap(p.rowStride / 4, height, Bitmap.Config.ARGB_8888)
        wide.copyPixelsFromBuffer(p.buffer)
        return Bitmap.createBitmap(wide, 0, 0, width, height)
    }

    private fun send(frame: Bitmap) {
        val w = writer ?: ImageWriter.Builder(renderer.input!!).setWidthAndHeight(frame.width, frame.height).setImageFormat(PixelFormat.RGBA_8888).build().also { writer = it }
        val image = w.dequeueInputImage()
        val p = image.planes[0]
        val row = IntArray(frame.width)
        for (y in 0 until frame.height) {
            frame.getPixels(row, 0, frame.width, 0, y, frame.width, 1)
            for (x in row.indices) {
                val at = y * p.rowStride + x * 4
                p.buffer.put(at, Color.red(row[x]).toByte()).put(at + 1, Color.green(row[x]).toByte())
                    .put(at + 2, Color.blue(row[x]).toByte()).put(at + 3, -1)
            }
        }
        w.queueInputImage(image)
    }

    private fun next(): Bitmap {
        val b = shown.poll(20, TimeUnit.SECONDS)
        assertNull("Failed, see the log", failure)
        assertNotNull("No frame shown", b)
        return b!!
    }

    /** A thick slanted outline on a light ground, a red mark top left and a blue one top right. */
    private fun picture() = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(Color.rgb(200, 180, 160))
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.RED; c.drawRect(0f, 0f, 30f, 30f, p)
        p.color = Color.BLUE; c.drawRect(290f, 0f, 320f, 30f, p)
        p.color = Color.BLACK; p.strokeWidth = 4f; c.drawLine(60f, 170f, 250f, 40f, p)
    }

    private fun near(name: String, wanted: Int, got: Int, by: Int = 6) {
        for (part in listOf(Color::red, Color::green, Color::blue)) {
            assertTrue("$name: wanted ${Integer.toHexString(wanted)}, got ${Integer.toHexString(got)}", abs(part(wanted) - part(got)) <= by)
        }
    }

    private fun checkPlace(out: Bitmap) {
        val s = out.width / 320f
        fun at(x: Int, y: Int) = out.getPixel((x * s).toInt(), (y * s).toInt())
        near("top left", Color.RED, at(15, 15))
        near("top right", Color.BLUE, at(305, 15))
        near("bottom left", Color.rgb(200, 180, 160), at(15, 165))
        near("line", Color.BLACK, at(155, 105), by = 30)
    }

    /** How abruptly brightness changes along a row: more = sharper. */
    private fun steepest(b: Bitmap): Int {
        val y = b.height * 105 / 180
        return (b.width * 130 / 320 until b.width * 180 / 320).maxOf { abs(Color.green(b.getPixel(it, y)) - Color.green(b.getPixel(it + 1, y))) }
    }

    @Test fun everyLevelKeepsTheFrameInPlaceAndSharpensIt() {
        assertNotNull(renderer.open())
        renderer.video(320, 180)
        window(960, 540)
        send(picture())
        val plain = next()
        checkPlace(plain)
        for (level in listOf(UpscaleLevel.LIGHT, UpscaleLevel.HIGH)) {
            // No new frame: the last one is drawn again, as when the video is paused.
            renderer.level(level)
            val out = next()
            checkPlace(out)
            assertTrue("$level: ${steepest(out)} against ${steepest(plain)}", steepest(out) > steepest(plain) * 1.15)
        }
        renderer.level(UpscaleLevel.OFF)
        assertTrue("Off is the plain frame again", next().sameAs(plain))
    }

    @Test fun changingMindWhileItPreparesIsQuickAndEndsRight() {
        assertNotNull(renderer.open())
        renderer.video(320, 180)
        window(960, 540)
        send(picture())
        val plain = next()
        repeat(5) { renderer.level(UpscaleLevel.HIGH); renderer.level(UpscaleLevel.LIGHT); renderer.level(UpscaleLevel.OFF) }
        renderer.level(UpscaleLevel.HIGH)
        val from = System.nanoTime()
        assertTrue(renderer.detach())
        val ms = (System.nanoTime() - from) / 1_000_000
        assertTrue("Waited $ms ms", ms < 1_000)
        Thread.sleep(3_000)
        shown.clear()
        window(960, 540)
        val out = next()
        checkPlace(out)
        assertTrue(steepest(out) > steepest(plain) * 1.15)
    }

    @Test fun theWindowCanGoAndComeBack() {
        assertNotNull(renderer.open())
        renderer.video(320, 180)
        renderer.level(UpscaleLevel.LIGHT)
        // Frames without a window are taken and not drawn: the decoder must never wait.
        repeat(5) { send(picture()); Thread.sleep(60) }
        assertEquals(0, shown.size)
        window(960, 540)
        checkPlace(next())
        renderer.detach()
        send(picture())
        shown.clear()
        window(640, 360)
        val out = next()
        assertEquals(640, out.width)
        checkPlace(out)
    }
}
