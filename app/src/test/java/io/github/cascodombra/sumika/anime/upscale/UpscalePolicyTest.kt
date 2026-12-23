package io.github.cascodombra.sumika.anime.upscale

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpscalePolicyTest {
    /** A 720p video on a 1080p picture area. */
    private val usual = UpscaleConditions(UpscaleLevel.HIGH, 1280, 720, 1920, 1080)

    private fun check(c: UpscaleConditions, attached: Boolean, level: UpscaleLevel, limit: UpscaleLimit) =
        assertEquals(UpscaleDecision(attached, level, limit), decideUpscale(c))

    @Test fun chosenLevelIsUsedWhenThePictureIsEnlarged() {
        check(usual, true, UpscaleLevel.HIGH, UpscaleLimit.NONE)
        check(usual.copy(choice = UpscaleLevel.LIGHT), true, UpscaleLevel.LIGHT, UpscaleLimit.NONE)
        check(usual.copy(choice = UpscaleLevel.OFF), false, UpscaleLevel.OFF, UpscaleLimit.NONE)
    }

    @Test fun nothingIsBuiltWhenThereIsNothingToGain() {
        check(usual.copy(videoWidth = 1920, videoHeight = 1080), false, UpscaleLevel.OFF, UpscaleLimit.NOT_NEEDED)
        // Upright phone: the picture is smaller than the video.
        check(usual.copy(screenWidth = 1080, screenHeight = 608), false, UpscaleLevel.OFF, UpscaleLimit.NOT_NEEDED)
        check(usual.copy(videoWidth = 0, videoHeight = 0), false, UpscaleLevel.OFF, UpscaleLimit.NONE)
        check(usual.copy(screenWidth = 0), false, UpscaleLevel.OFF, UpscaleLimit.NONE)
        check(usual.copy(pictureInPicture = true), false, UpscaleLevel.OFF, UpscaleLimit.SMALL_WINDOW)
        check(usual.copy(hdr = true), false, UpscaleLevel.OFF, UpscaleLimit.HDR)
        check(usual.copy(supported = false), false, UpscaleLevel.OFF, UpscaleLimit.UNSUPPORTED)
    }

    @Test fun whatComesAndGoesNeverMovesTheDecoder() {
        check(usual.copy(batterySaver = true), true, UpscaleLevel.OFF, UpscaleLimit.BATTERY_SAVER)
        check(usual.copy(thermal = 3), true, UpscaleLevel.OFF, UpscaleLimit.HEAT)
    }

    @Test fun theLowestLimitWins() {
        check(usual.copy(thermal = 2), true, UpscaleLevel.LIGHT, UpscaleLimit.HEAT)
        check(usual.copy(thermal = 2, choice = UpscaleLevel.LIGHT), true, UpscaleLevel.LIGHT, UpscaleLimit.NONE)
        check(usual.copy(ceiling = UpscaleLevel.LIGHT), true, UpscaleLevel.LIGHT, UpscaleLimit.TOO_SLOW)
        check(usual.copy(ceiling = UpscaleLevel.LIGHT, thermal = 3), true, UpscaleLevel.OFF, UpscaleLimit.HEAT)
        check(usual.copy(ceiling = UpscaleLevel.OFF), true, UpscaleLevel.OFF, UpscaleLimit.TOO_SLOW)
    }

    @Test fun unknownSavedChoiceMeansOff() {
        assertEquals(UpscaleLevel.OFF, UpscaleLevel.of(null))
        assertEquals(UpscaleLevel.OFF, UpscaleLevel.of("ultra"))
        UpscaleLevel.entries.forEach { assertEquals(it, UpscaleLevel.of(it.key)) }
    }

    @Test fun whatWasTooMuchIsNotTriedAgainAtTheSameLoad() {
        val e = Endurance()
        e.load = 1280f * 720
        assertEquals(UpscaleLevel.HIGH, e.ceiling)
        e.failed(UpscaleLevel.HIGH)
        assertEquals(UpscaleLevel.LIGHT, e.ceiling)
        e.load = 848f * 480
        assertEquals(UpscaleLevel.HIGH, e.ceiling)
        e.load = 1280f * 720
        assertEquals(UpscaleLevel.LIGHT, e.ceiling)
        // Twice the speed, twice the frames.
        e.load = 848f * 480 * 2.5f
        e.failed(UpscaleLevel.LIGHT)
        assertEquals(UpscaleLevel.OFF, e.ceiling)
        e.load = 1280f * 720
        assertEquals(UpscaleLevel.LIGHT, e.ceiling)
        e.forget()
        assertEquals(UpscaleLevel.HIGH, e.ceiling)
    }

    /** Frames drawn before the meter complains, or null within [limit]. */
    private fun LoadMeter.run(limit: Int = 2_000, frame: (Int) -> Pair<Int, Boolean>): Int? =
        (0 until limit).firstOrNull { i -> frame(i).let { (asked, late) -> frame(asked, late) } }

    @Test fun everyFrameDrawnIsFineEvenWhenThePlayerRunsAhead() {
        assertEquals(null, LoadMeter().run { 1 to false })
        // The player counts a frame before it gets here: two, then none.
        assertEquals(null, LoadMeter().run { (if (it % 2 == 0) 2 else 0) to false })
    }

    @Test fun halfTheFramesMissingIsNoticedInAFewSeconds() {
        val at = LoadMeter().run { 2 to false }
        assertTrue("$at", at != null && at < 100)
        assertTrue(LoadMeter().run { 1 to true } != null)
    }

    @Test fun oneHiccupChangesNothing() {
        assertEquals(null, LoadMeter().run { (if (it == 100) 30 else 1) to false })
        assertEquals(null, LoadMeter().run { 1 to (it in 60..70) })
    }

    @Test fun afterASeekTheCountStartsOver() {
        val m = LoadMeter()
        repeat(20) { assertEquals(null, m.run(60) { 2 to false }); m.reset() }
        assertFalse(m.frame(500, true))
    }

    @Test fun shaderFilesAreComplete() {
        val light = parseNetwork(File("src/main/assets/upscaler/light.glsl").readText())
        val high = parseNetwork(File("src/main/assets/upscaler/high.glsl").readText())
        assertEquals(listOf(listOf(0), listOf(1), listOf(2), listOf(3)), light.map { it.inputs })
        assertEquals((0..6).map { listOf(it) } + listOf((1..7).toList()), high.map { it.inputs })
        (light + high).forEach { p ->
            assertTrue(p.body.contains("void main()"))
            p.inputs.indices.forEach { assertTrue(p.body.contains("t$it")) }
            assertFalse(p.body.contains("t${p.inputs.size},"))
        }
    }
}
