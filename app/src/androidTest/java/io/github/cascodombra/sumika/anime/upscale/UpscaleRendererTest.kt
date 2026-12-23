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
import android.util.Log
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
    private var renderer = stage()
    private val shown = LinkedBlockingQueue<Bitmap>()
    private var thread = HandlerThread("reader").apply { start() }
    private var reader: ImageReader? = null
    private var writer: ImageWriter? = null

    private fun stage() = UpscaleRenderer(assets, askedSoFar = { 0 }, onFailed = { failure = it }, onTooSlow = {})

    @After fun close() {
        writer?.close()
        writer = null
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

    /** A stage of its own for these frames. What comes out for the last one. */
    private fun play(level: UpscaleLevel, width: Int, height: Int, frames: List<Bitmap>, screen: Int = width * 2): Bitmap {
        close()
        shown.clear()
        reader = null
        renderer = stage()
        assertNotNull(renderer.open())
        renderer.video(width, height)
        renderer.level(level)
        Thread.sleep(2_500)
        thread = HandlerThread("reader").apply { start() }
        window(screen, screen * height / width)
        return frames.map { send(it); next() }.last()
    }

    /** The largest difference of a colour, and how many pixels differ by more than [by]. */
    private fun apart(a: Bitmap, b: Bitmap, by: Int): Pair<Int, Int> {
        val x = IntArray(a.width * a.height).also { a.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
        val y = IntArray(x.size).also { b.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
        val each = x.indices.map { i -> maxOf(abs(Color.red(x[i]) - Color.red(y[i])), abs(Color.green(x[i]) - Color.green(y[i])), abs(Color.blue(x[i]) - Color.blue(y[i]))) }
        return each.max() to each.count { it > by }
    }

    /** Lines all over, and a ball at ([x], [y]). The size is no multiple of the squares the stage works in. */
    private fun scene(x: Float, y: Float, light: Int = 0) = Bitmap.createBitmap(330, 186, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(Color.rgb(120 + light, 100 + light, 90 + light))
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.rgb(20 + light, 10 + light, 30 + light); p.strokeWidth = 2f
        for (i in 0..12) c.drawLine(i * 30f, 0f, i * 22f + 20f, 186f, p)
        p.color = Color.WHITE; c.drawCircle(x, y, 14f, p)
    }

    @Test fun whatIsKeptFromEarlierFramesLooksLikeDrawingEverything() {
        for (level in listOf(UpscaleLevel.LIGHT, UpscaleLevel.HIGH)) {
            // Moves across the squares and ends in the last corner, half outside.
            val moves = List(12) { scene(20f + it * 28f, 20f + it * 15f) }
            val (most, off) = apart(play(level, 330, 186, moves), play(level, 330, 186, moves.takeLast(1)), by = 2)
            assertTrue("$level, moving: $off pixels, up to $most", off == 0)
            // One step a frame is never a change by itself.
            val fade = List(41) { scene(150f, 90f, light = it) }
            val (far, many) = apart(play(level, 330, 186, fade), play(level, 330, 186, fade.takeLast(1)), by = 3)
            assertTrue("$level, fading: $many pixels, up to $far", many == 0)
            // Another scene, then the same frame again.
            val cut = listOf(scene(40f, 40f), scene(300f, 150f, light = 90), scene(300f, 150f, light = 90))
            val (cutMost, cutOff) = apart(play(level, 330, 186, cut), play(level, 330, 186, cut.takeLast(1)), by = 2)
            assertTrue("$level, cut: $cutOff pixels, up to $cutMost", cutOff == 0)
        }
    }

    @Test fun aPictureThatStandsStillCostsLittle() {
        fun big(seed: Int) = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            val p = Paint()
            for (y in 0 until 90) for (x in 0 until 160) {
                p.color = Color.rgb((x * 37 + y * 91 + seed * 53) and 255, (x * 11 + seed * 97) and 255, (y * 29 + seed * 71) and 255)
                c.drawRect(x * 8f, y * 8f, x * 8f + 8f, y * 8f + 8f, p)
            }
        }
        val pictures = List(2) { big(it) }
        // A small screen: enlarging and reading it back must not hide what the network takes.
        play(UpscaleLevel.HIGH, 1280, 720, pictures, screen = 320)
        fun time(frame: (Int) -> Bitmap) = (0 until 8).map { i ->
            send(frame(i))
            // From here on it is the stage's work and one copy of the screen, the same for both.
            val from = System.nanoTime()
            next()
            (System.nanoTime() - from) / 1_000_000
        }.drop(2).sorted()[3]
        val moving = time { pictures[it % 2] }
        val still = time { pictures[1] }
        Log.i("UpscaleTest", "720p high: all moving $moving ms, still $still ms")
        assertTrue("still $still ms, moving $moving ms", still * 2 < moving)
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
