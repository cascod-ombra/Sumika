package io.github.cascodombra.sumika.anime.tv

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.Video
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.anime.EpisodeReady
import io.github.cascodombra.sumika.anime.Patience
import io.github.cascodombra.sumika.anime.PlaybackFailure
import io.github.cascodombra.sumika.anime.Segment
import io.github.cascodombra.sumika.anime.VideoOption
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.EpisodeEntity
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class KeepingTest {
    private class Screen : TvScreen {
        override var events: TvEvents? = null
        var at = 100_000L
        var length = 1_400_000L
        var on = true
        var released = 0
        val commands = ArrayList<String>()
        override val resumePoint get() = at
        override fun getCurrentPosition() = at
        override fun getDuration() = length
        override fun isPlaying() = on
        override fun getPlayWhenReady() = on
        override fun play() { on = true; commands += "play" }
        override fun pause() { on = false; commands += "pause" }
        override fun seekTo(positionMs: Long) { at = positionMs; commands += "seek $positionMs" }
        override fun release() { released++ }
    }

    private class World : KeeperWorld {
        override var autoplay = true
        override var autoSkip = false
        override val cap: Int? = null
        var time = 0L
        var saved = ArrayList<Triple<Place, Int?, Boolean>>()
        val put = ArrayList<String>()
        var over = 0
        var message: Int? = null
        var openFails: () -> Throwable? = { null }
        var putFails: () -> Throwable? = { null }
        var opened = 0
        var refreshed = 0
        var connects: TvScreen? = Screen()
        var parts: List<Segment> = emptyList()
        /** The next second is let through by hand. */
        var second = CompletableDeferred<Unit>()
        override fun clock() = time
        override fun sinceBoot() = time
        override suspend fun pause(ms: Long) { time += ms }
        override suspend fun second() = second.await()
        override suspend fun await(patience: Patience) = patience.nextDelayMs()?.let { time += it } != null
        override suspend fun internet() {}
        override suspend fun connect(target: TvTarget) = connects
        override suspend fun open(episodeId: Long, again: Boolean): EpisodeReady { opened++; openFails()?.let { throw it }; return ready(episodeId) }
        override suspend fun videosAgain(ready: EpisodeReady): List<VideoOption> { refreshed++; return ready.videos }
        override suspend fun put(session: TvSession, from: Long, play: Boolean) {
            put += "${session.episodeId}/${session.index} at $from ${if (play) "playing" else "paused"}"
            putFails()?.let { throw it }
        }
        override suspend fun segments(session: TvSession) = parts
        override suspend fun tick(session: TvSession) {}
        override fun save(place: Place, privateSession: Int?, last: Boolean) { saved += Triple(place, privateSession, last) }
        override fun changed(session: TvSession) {}
        override fun over(session: TvSession, message: Int?) { over++; this.message = message; session.screen?.release() }
        fun tick() { val now = second; second = CompletableDeferred(); now.complete(Unit) }
    }

    private companion object {
        val target = TvTarget(TvDevice("id", "TV", "", InetAddress.getLoopbackAddress(), URI("http://tv/"), null))
        fun episode(id: Long) = EpisodeEntity(id = id, animeId = 1, url = "$id", name = "Episode $id")
        fun ready(id: Long, last: Long = 3) = EpisodeReady(
            AnimeEntity(id = 1, source = 1, url = "", title = "Series"), episode(id),
            listOf("One", "Two").map { VideoOption(it, Video("http://$it", "$it 1080p", "http://$it")) },
            if (id > 1) episode(id - 1) else null, if (id < last) episode(id + 1) else null,
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val world = World()
    private val screen = Screen()

    private fun session(id: Long = 1, private: Int? = null, change: TvSession.() -> Unit = {}) = TvSession(target, id, private).apply {
        ready(id).let { has(it); videos = it.videos }
        screen = this@KeepingTest.screen
        onTv = true
        duration = 1_400_000
        everPlayed = true
        change()
    }
    private fun keep(session: TvSession = session()) = Keeping(session, world, scope).apply { start() }

    @Test fun takingOverDoesNotTouchTheTelevision() {
        val k = keep()
        assertSame(k, screen.events)
        assertTrue(screen.commands.isEmpty() && world.put.isEmpty() && world.over == 0)
    }

    @Test fun theNextEpisodeStartsOnTheSamePlayer() {
        val k = keep()
        k.atEnd()
        assertEquals(listOf("2/0 at 0 playing"), world.put)
        assertEquals(Triple(Place(1, 1_400_000, 1_400_000), null, true), world.saved.single())
        assertEquals(2, k.session.episodeId)
        assertSame(screen, k.session.screen)
        assertEquals(0, screen.released)
        assertEquals(0, world.over)
        assertTrue(k.session.settled)
    }

    @Test fun nothingAfterTheEndIsNotAProblem() {
        for (set in listOf<(TvSession) -> Unit>({ it.has(ready(1, last = 1)) }, { it.sleepAtEnd = true }, { world.autoplay = false })) {
            world.over = 0
            world.autoplay = true
            val s = session().also(set)
            Keeping(s, world, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)).apply { start(); atEnd() }
            assertEquals(1, world.over)
            assertNull(world.message)
            assertTrue(world.put.isEmpty())
        }
    }

    @Test fun anEndThatWasWaitingForTheNextOneGoesOn() {
        keep(session { upNext = true })
        assertEquals(listOf("2/0 at 0 playing"), world.put)
    }

    @Test fun theSleepTimerPausesAndNothingMore() {
        world.time = 5_000
        keep(session { sleepAt = 6_000 })
        world.tick()
        assertTrue(screen.on)
        world.time = 6_000
        world.tick()
        assertFalse(screen.on)
        assertEquals(0, world.over)
    }

    @Test fun openingsAreSkippedOnce() {
        world.autoSkip = true
        world.parts = listOf(Segment(90_000, 180_000, ChapterType.Opening, ""))
        keep()
        world.tick()
        assertEquals(listOf("seek 180000"), screen.commands)
        screen.at = 95_000
        world.tick()
        assertEquals(1, screen.commands.size)
    }

    @Test fun aServerThatDoesNotWorkIsRefreshedThenChangedThenGivenUp() {
        val expired = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
            403, "HTTP 403", null, emptyMap(), androidx.media3.datasource.DataSpec(android.net.TestUri.make()), ByteArray(0),
        )
        world.putFails = { expired }
        val k = keep()
        k.trouble(expired)
        assertEquals(1, world.refreshed)
        assertTrue(world.put.any { it.startsWith("1/1 at 100000") })
        assertEquals(1, world.over)
        assertEquals(R.string.player_tv_gave_up, world.message)
        assertEquals(1, screen.released)
        assertFalse(scope.isActive)
    }

    @Test fun troubleThatPassesLeavesThingsAsTheyWere() {
        screen.on = false
        val k = keep()
        k.trouble(UnknownHostException())
        assertEquals("1/0 at 100000 paused", world.put.single())
        assertTrue(k.session.settled)
    }

    @Test fun troubleAlreadyThereIsGoneOnWith() {
        keep(session { trouble = PlaybackFailure.NETWORK })
        assertEquals(1, world.put.size)
    }

    @Test fun aMissingNetworkIsWaitedForTenMinutes() {
        world.openFails = { UnknownHostException() }
        keep().atEnd()
        assertTrue(world.time in 540_000..660_000)
        assertTrue(world.opened > 10)
        assertEquals(R.string.player_tv_gave_up, world.message)
        world.over = 0
        val other = World().apply { openFails = { if (time < 60_000) UnknownHostException() else null } }
        Keeping(session(), other, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)).apply { start(); atEnd() }
        assertEquals(0, other.over)
        assertEquals(1, other.put.size)
    }

    @Test fun whatIsNotTheNetworkIsNotTriedForTenMinutes() {
        world.openFails = { IllegalStateException("no") }
        keep().atEnd()
        assertEquals(1, world.opened)
        assertEquals(1, world.over)
    }

    @Test fun aTelevisionChosenButStillEmptyGetsItsEpisode() {
        keep(TvSession(target, 1, null))
        assertEquals(listOf("1/0 at 0 playing"), world.put)
        world.connects = null
        Keeping(TvSession(target, 1, null), world, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)).start()
        assertEquals(R.string.player_tv_lost, world.message)
    }

    @Test fun onlyAnEndNobodyAskedForIsTold() {
        for ((why, text) in listOf(TvEnd.STOPPED_THERE to null, TvEnd.LOST to R.string.player_tv_lost, TvEnd.REFUSED to R.string.player_tv_refused)) {
            Keeping(session(), world, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)).apply { start(); ended(why) }
            assertEquals(text, world.message)
        }
        assertEquals(3, world.over)
    }

    @Test fun stopSavesReleasesAndHappensOnce() {
        val k = keep()
        k.finish()
        k.finish()
        k.atEnd()
        k.trouble(IOException())
        assertEquals(1, world.over)
        assertNull(world.message)
        assertEquals(1, screen.released)
        assertNull(screen.events)
        assertEquals(Triple(Place(1, 100_000, 1_400_000), null, true), world.saved.single())
    }

    @Test fun incognitoGoesWithEverySaveAlsoInTheNextEpisode() {
        val k = keep(session(private = 7))
        k.atEnd()
        k.finish()
        assertEquals(listOf(1L, 2L), world.saved.map { it.first.episodeId })
        assertTrue(world.saved.all { it.second == 7 })
    }

    @Test fun givenBackItIsTheSameAndUntouched() {
        val s = session()
        val k = keep(s)
        val before = listOf(s.screen, s.ready, s.videos, s.skipped, s.resume, s.fallback)
        k.give()
        before.zip(listOf(s.screen, s.ready, s.videos, s.skipped, s.resume, s.fallback)).forEach { (a, b) -> assertSame(a, b) }
        assertTrue(s.settled)
        assertNull(screen.events)
        assertTrue(screen.commands.isEmpty() && world.saved.isEmpty())
        assertEquals(0, screen.released + world.over)
        assertFalse(scope.isActive)
    }

    @Test fun leftForAnotherOnlyThatOneIsDoneWithAfterwards() {
        val k = keep()
        k.go(3)
        assertEquals("pause", screen.commands.single())
        assertEquals(listOf(false, true), world.saved.map { it.third })
        assertTrue(world.saved.all { it.first == Place(1, 100_000, 1_400_000) })
        assertEquals(listOf("3/0 at 0 playing"), world.put)
    }
}
