package io.github.cascodombra.sumika.anime.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import java.io.IOException
import org.junit.Test

class TvRecoveryTest {
    private val now = 100_000L
    private fun stop(
        at: Long = 10_000, length: Long = 60_000, finished: Boolean = false, ours: Boolean = true, empty: Boolean = false,
        hungry: Long = 0, fed: Long = 0, broken: Long = 0, cut: Long = 0, changed: Long = 0, silent: Long = 0,
        again: Long = 0, cameBackEmpty: Boolean = false, first: Long = now - 1_000,
        parts: Boolean = true, sending: Boolean = false, playing: Long = 0,
    ) = stopped(now, at, length, finished, ours, empty, hungry, fed, broken, cut, changed, silent, again, cameBackEmpty, first, brokeAlone(parts, sending, finished, cut, playing))

    @Test fun aConnectionThatBrokeByItself() {
        // Stop: cut and stopped together.
        assertEquals(TvStop.LEAVE, stop(cut = now - 2_000, playing = now - 2_500))
        assertEquals(TvStop.LEAVE, stop(cut = now - 2_000, playing = now - 1_000))
        // It played on for ten seconds out of what it had.
        assertEquals(TvStop.HEAL, stop(cut = now - 12_000, playing = now - 2_000))
        assertEquals(TvStop.HEAL, stop(cut = now - 80_000, playing = now - 2_000))
        assertEquals(TvStop.LEAVE, stop(cut = now - 12_000, playing = now - 2_000, parts = false))
        assertEquals(TvStop.LEAVE, stop(cut = now - 12_000, playing = now - 2_000, sending = true))
        assertEquals(TvStop.LEAVE, stop(cut = now - 12_000, playing = now - 2_000, finished = true))
        assertEquals(TvStop.LEAVE, stop(cut = now - 12_000, playing = now - 2_000, ours = false))
        assertEquals(TvStop.ENDED, stop(at = 55_000, cut = now - 12_000, playing = now - 2_000))
        // A time seek forgets the cut (see TvServerTest).
        assertEquals(TvStop.LEAVE, stop(cut = 0, playing = now - 2_000))
    }

    @Test fun anAttemptThatNeverLeftThePhoneDoesNotCount() {
        val attempts = TvAttempts()
        attempts.tried()
        attempts.tried()
        attempts.spared()
        assertEquals(3_000L, attempts.nextDelayMs())
        attempts.reset()
        attempts.spared()
        assertEquals(1_000L, attempts.nextDelayMs())
    }

    @Test fun theNetworkInUseComesFirstAndThePretendOneLast() {
        assertEquals("b", chooseHome(listOf("a" to true, "b" to true)) { it == "b" })
        assertEquals("a", chooseHome(listOf("a" to true, "c" to true)) { it == "b" })
        assertEquals("a", chooseHome(listOf("mobile" to false, "a" to true)) { it == "mobile" })
        assertEquals("mobile", chooseHome(listOf("mobile" to false)) { false })
        assertNull(chooseHome(emptyList<Pair<String, Boolean>>()) { true })
    }

    @Test fun outsideTheHouseOnlyIfTheNetworkIsStillThere() {
        var unbound = 0
        bindOr({ true }, { throw IOException("EPERM") }) { unbound++ }
        bindOr({ false }, {}) { unbound++ }
        assertEquals(1, unbound)
        assertThrows(IOException::class.java) { bindOr({ false }, { throw IOException("EPERM") }) { unbound++ } }
        assertEquals(1, unbound)
    }

    @Test fun aTelevisionThatDoesNotWantTheLengthIsRememberedAndOnlyThat() {
        val plain = TvPlain<String>()
        val loads = ArrayList<Pair<Long, Boolean>>()
        fun offer(tv: String, refuse: (Long, Boolean) -> Boolean) = plain.offer(tv, 5_000) { ms, details ->
            loads += ms to details
            if (refuse(ms, details)) throw TvRefused("SetAVTransportURI", 716)
        }
        offer("good") { _, _ -> false }
        offer("odd") { ms, _ -> ms > 0 }
        offer("odd") { ms, _ -> ms > 0 }
        offer("odder") { _, details -> details }
        assertEquals(listOf(5_000L to true, 5_000L to true, 0L to true, 0L to true, 5_000L to true, 0L to true, 0L to false), loads)
        // Refused whatever it is told: nothing to do with the length.
        assertThrows(TvRefused::class.java) { offer("never") { _, _ -> true } }
        assertEquals(5_000L, plain.length("never", 5_000))
        assertEquals(5_000L, plain.length("good", 5_000))
        assertEquals(0L, plain.length("odd", 5_000))
    }

    @Test fun thePlaceAfterAJump() {
        // From the start, then its remote went to 20:00: it counts from there, or from the start of the episode.
        fun fromTheStart() = TvClock().apply { start(0); assertEquals(60_000L, episode(60_000, 60_000)); jumped(1_200_000) }
        assertEquals(1_203_000L, fromTheStart().episode(1_203_000, 1_203_000))
        assertEquals(1_203_000L, fromTheStart().episode(3_000, 1_203_000))
        // From here a new stream starts: whichever way it counts now, not as before.
        val clock = TvClock()
        clock.start(600_000)
        assertEquals(660_000L, clock.episode(60_000, 660_000))
        clock.start(1_200_000)
        assertEquals(1_205_000L, clock.episode(1_205_000, 1_204_000))
        clock.start(300_000)
        assertEquals(304_000L, clock.episode(4_000, 304_000))
        // What it still says of the point before decides nothing.
        clock.start(300_000)
        clock.episode(660_000, 300_000)
        assertEquals(306_000L, clock.episode(6_000, 305_000))
    }

    @Test fun theArrowsOfARemoteCountAsItsTelevisionDoes() {
        // Resumed at 20:00, a minute later it shows 1:00 and is asked for ten seconds more.
        val clock = TvClock()
        clock.start(1_200_000)
        assertEquals(0L, clock.shift)
        clock.episode(60_000, 1_260_000)
        assertEquals(1_200_000L, clock.shift)
        clock.jumped(1_266_000)
        assertEquals("until it says where it is", 1_200_000L, clock.shift)
        // Most go on from the time asked for, some start again from zero.
        assertEquals(1_273_000L, clock.episode(73_000, 1_269_000))
        assertEquals(1_200_000L, clock.shift)
        clock.jumped(1_278_000)
        assertEquals(1_281_000L, clock.episode(3_000, 1_281_000))
        assertEquals(1_278_000L, clock.shift)
        assertEquals(1_290_000L, clock.asked(12_000))
        // One that reads the times inside the stream.
        clock.start(1_200_000)
        clock.episode(1_260_000, 1_260_000)
        assertEquals(0L, clock.shift)
        assertEquals(1_270_000L, clock.asked(1_270_000))
        assertEquals(0L, clock.asked(0))
    }

    @Test fun theArrowBackAlsoGoesBeforeTheResumePoint() {
        val clock = TvClock()
        clock.start(1_200_000)
        clock.episode(4_000, 1_204_000)
        assertEquals(1_194_000L, clock.asked(0))
        // And again from there.
        clock.jumped(1_192_000)
        clock.episode(3_000, 1_195_000)
        assertEquals(1_185_000L, clock.asked(0))
        // Later on, zero is really the start of what it has.
        clock.episode(60_000, 1_252_000)
        assertEquals(1_192_000L, clock.asked(0))
        clock.start(4_000)
        clock.episode(2_000, 6_000)
        assertEquals(0L, clock.asked(0))
    }

    @Test fun oneSampleIsNeverEnough() {
        assertEquals(TvStop.WAIT, stop(first = 0))
        assertEquals(TvStop.WAIT, stop(first = now - 999, broken = now))
        assertEquals(TvStop.WAIT, stop(first = 0, at = 60_000))
    }

    @Test fun endOfTheEpisode() {
        assertEquals(TvStop.ENDED, stop(at = 50_000, broken = now))
        assertEquals(TvStop.ENDED, stop(length = 0, finished = true))
        assertEquals(TvStop.ENDED, stop(length = -1, finished = true))
        assertEquals(TvStop.LEAVE, stop(length = 0))
        assertEquals(TvStop.LEAVE, stop(finished = true))
    }

    @Test fun pressingStopCanAlsoCutTheConnection() {
        assertEquals(TvStop.LEAVE, stop())
        assertEquals(TvStop.LEAVE, stop(cut = now))
        assertEquals(TvStop.LEAVE, stop(ours = false, empty = true, cut = now))
        assertEquals(TvStop.LEAVE, stop(cut = now, changed = now - 60_000))
    }

    @Test fun someoneElseOrSwitchedOff() {
        assertEquals(TvStop.LEAVE, stop(ours = false, hungry = now, changed = now))
        assertEquals(TvStop.LEAVE, stop(ours = false, empty = true, silent = now, cameBackEmpty = true))
        assertEquals(TvStop.HEAL, stop(ours = false, empty = true, changed = now))
    }

    @Test fun stillWaitingOrJustRecovered() {
        assertEquals(TvStop.HEAL, stop(hungry = 1))
        assertEquals(TvStop.HEAL, stop(fed = now - 45_000))
        assertEquals(TvStop.HEAL, stop(broken = now))
        assertEquals(TvStop.HEAL, stop(changed = now))
        assertEquals(TvStop.HEAL, stop(changed = now - 46_000, cut = now - 40_000))
        assertEquals(TvStop.HEAL, stop(silent = now))
        assertEquals(TvStop.HEAL, stop(again = now))
        val old = now - 45_001
        assertEquals(TvStop.LEAVE, stop(fed = old, broken = old, changed = old, cut = old, silent = old, again = old))
    }

    @Test fun eightAttemptsThenOnlyAMinuteOfRealProgressStartsOver() {
        val tries = TvAttempts()
        for (seconds in listOf(1, 3, 8, 15, 30, 30, 30, 30)) {
            assertEquals(seconds * 1_000L, tries.nextDelayMs())
            tries.tried()
        }
        assertNull(tries.nextDelayMs())
        tries.movedTo(0)
        tries.movedTo(600_000)
        repeat(60) { tries.movedTo(600_000 + it * 1_000L) }
        assertNull(tries.nextDelayMs())
        tries.movedTo(660_000)
        assertEquals(1_000L, tries.nextDelayMs())
    }
}
