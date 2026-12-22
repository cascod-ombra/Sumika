package io.github.cascodombra.sumika.anime

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerFallbackTest {
    private val other = PlaybackFailure.OTHER
    private fun option(label: String, host: String, height: Int? = null) = ServerOption(label, host, height)

    /** Follows the choices until it gives up. */
    private fun order(options: List<ServerOption>, start: Int, cap: Int? = null, max: Int = 8): List<String> {
        val fallback = ServerFallback(max)
        val seen = mutableListOf(options[start].label)
        var at = start
        while (true) {
            val step = fallback.next(options, at, other, cap)
            if (step !is FallbackStep.Switch) return seen.also { assertEquals(FallbackStep.GiveUp, step) }
            at = step.index
            seen += options[at].label
        }
    }

    @Test fun anotherServerComesBeforeAnotherQualityOfTheSameOne() {
        val options = listOf(option("A 1080p", "a", 1080), option("A 720p", "a", 720), option("B 720p", "b", 720), option("B 1080p", "b", 1080))
        assertEquals(listOf("A 1080p", "B 1080p", "A 720p", "B 720p"), order(options, 0))
    }

    @Test fun aSubNeverBecomesADubWhileThereIsAnotherSub() {
        val options = listOf(option("A Sub", "a"), option("B Dub", "b"), option("A2 Sub", "a"), option("C (ITA)", "c"))
        assertEquals(listOf("A Sub", "A2 Sub", "B Dub", "C (ITA)"), order(options, 0))
    }

    @Test fun mobileDataLimitIsKeptWhileSomethingWithinItIsLeft() {
        val options = listOf(option("A 720p", "a", 720), option("B 1080p", "b", 1080), option("B 480p", "b", 480))
        assertEquals(listOf("A 720p", "B 480p", "B 1080p"), order(options, 0, cap = 720))
    }

    @Test fun twoServersWithTheSameLabelAreBothTried() {
        val options = listOf(option("1080p", "a", 1080), option("1080p", "b", 1080), option("1080p", "c", 1080))
        assertEquals(3, order(options, 0).size)
    }

    @Test fun everyStreamIsTriedOnceAndNotForever() {
        val many = (1..30).map { option("S$it x", "h$it") }
        assertEquals(9, order(many, 0).size)
        assertEquals(listOf("only"), order(listOf(option("only", "a")), 0))
    }

    @Test fun refusedLinksAreAskedForAgainOnlyOnce() {
        val fallback = ServerFallback()
        val options = listOf(option("A", "a"), option("B", "b"))
        assertEquals(FallbackStep.Refresh, fallback.next(options, 0, PlaybackFailure.LINK, null))
        assertEquals(FallbackStep.Switch(1), fallback.next(options, 0, PlaybackFailure.LINK, null))
        assertEquals(FallbackStep.GiveUp, fallback.next(options, 1, PlaybackFailure.LINK, null))
        fallback.reset()
        assertEquals(FallbackStep.Refresh, fallback.next(options, 0, PlaybackFailure.LINK, null))
    }

    @Test fun aListThatChangedInTheMeantimeIsSafe() {
        val fallback = ServerFallback()
        assertEquals(FallbackStep.GiveUp, fallback.next(emptyList(), 0, other, null))
        assertEquals(FallbackStep.GiveUp, fallback.next(listOf(option("A", "a")), 5, other, null))
    }

    @Test fun kindIsReadFromWholeWords() {
        assertEquals(setOf("sub", "ita"), streamKind("Doodstream - SUB ITA 1080p"))
        assertEquals(emptySet<String>(), streamKind("Subaru stream capital"))
    }
}
