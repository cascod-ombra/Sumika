package io.github.cascodombra.sumika.sample.anime

import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource

/**
 * Test source with public sample streams. Uses the hoster API (lib 16+ style) so Sumika's hoster
 * path, lazy hosters and external subtitles are exercised, like with real extensions.
 */
class TestVideosSource : AnimeHttpSource() {
    override val name = "Sumika test videos"
    override val baseUrl = "https://example.invalid"
    override val lang = "en"
    override val supportsLatest = false

    private val catalogue = listOf(
        anime("/bbb", "Big Buck Bunny (test)", POSTER, "Blender Foundation short film (CC BY 3.0), as MP4, HLS and DASH test streams."),
        anime("/bipbop", "Bip Bop (HLS test)", POSTER, "Apple HLS example: several qualities, alternate audio and subtitles."),
    )

    override suspend fun getPopularAnime(page: Int) = AnimesPage(catalogue, false)
    override suspend fun getLatestUpdates(page: Int) = AnimesPage(emptyList(), false)
    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList) =
        AnimesPage(catalogue.filter { it.title.contains(query, ignoreCase = true) }, false)

    override suspend fun getAnimeDetails(anime: SAnime): SAnime =
        catalogue.first { it.url == anime.url }.also { it.initialized = true }

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = when (anime.url) {
        "/bbb" -> listOf(
            episode("/bbb/5", "Episode 5 · First three servers do not work", 5f),
            // Added in version 14.3, to test "new episodes" in Sumika's library check.
            episode("/bbb/4", "Episode 4 · MP4 (new)", 4f).also { it.date_upload = 1_766_100_000_000L },
            episode("/bbb/3", "Episode 3 · DASH", 3f),
            episode("/bbb/2", "Episode 2 · HLS", 2f),
            episode("/bbb/1", "Episode 1 · MP4 with external subtitles", 1f),
        )
        else -> listOf(episode("/bipbop/1", "Episode 1 · HLS with audio and subtitle tracks", 1f))
    }

    override suspend fun getHosterList(episode: SEpisode): List<Hoster> = when (episode.url) {
        "/bbb/1" -> listOf(
            Hoster(
                hosterName = "Google test media",
                videoList = listOf(
                    Video(
                        videoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4",
                        videoTitle = "180p",
                        subtitleTracks = listOf(Track(VTT, "English (external)"), Track(generatedVtt(), "Every 5 s (generated)")),
                        preferred = true,
                    ),
                ),
            ),
        )
        "/bbb/2" -> listOf(
            Hoster(hosterName = "Mux", videoList = listOf(Video(videoUrl = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", videoTitle = "Auto"))),
            // Lazy hoster: its videos are asked only when needed (getVideoList(hoster)).
            Hoster(hosterUrl = "lazy", hosterName = "Google (lazy)", videoList = null),
        )
        "/bbb/4" -> listOf(
            Hoster(hosterName = "Google test media", videoList = listOf(Video(videoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4", videoTitle = "180p"))),
        )
        // Each of the first three fails in its own way: link refused, not a video, address that does not exist.
        "/bbb/5" -> listOf(
            Hoster(hosterName = "Refused", videoList = listOf(Video(videoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/missing.mp4", videoTitle = "720p"))),
            Hoster(hosterName = "Web page", videoList = listOf(Video(videoUrl = "https://example.com/video.mp4", videoTitle = "720p"))),
            Hoster(hosterName = "No such host", videoList = listOf(Video(videoUrl = "https://cdn.example.invalid/video.mp4", videoTitle = "480p"))),
            Hoster(hosterName = "Google test media", videoList = listOf(Video(videoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4", videoTitle = "180p"))),
        )
        "/bbb/3" -> listOf(
            Hoster(hosterName = "Akamai", videoList = listOf(Video(videoUrl = "https://dash.akamaized.net/akamai/bbb_30fps/bbb_30fps.mpd", videoTitle = "DASH"))),
        )
        else -> listOf(
            Hoster(
                hosterName = "Apple",
                videoList = listOf(
                    Video(videoUrl = "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_ts/master.m3u8", videoTitle = "Auto"),
                ),
            ),
        )
    }

    override suspend fun getVideoList(hoster: Hoster): List<Video> =
        if (hoster.hosterUrl == "lazy") {
            listOf(Video(videoUrl = "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4", videoTitle = "180p"))
        } else {
            hoster.videoList.orEmpty()
        }

    private fun anime(url: String, title: String, cover: String, description: String) = SAnime.create().also {
        it.url = url
        it.title = title
        it.thumbnail_url = cover
        it.description = description
        it.author = "Test streams"
        it.genre = "Test, Animation"
        it.status = SAnime.COMPLETED
    }

    private fun episode(url: String, name: String, number: Float) = SEpisode.create().also {
        it.url = url
        it.name = name
        it.episode_number = number
        it.date_upload = 1_765_000_000_000L
    }

    /** A WebVTT file inside a data: URI, one cue every 5 seconds for 10 minutes: easy to spot at any position. */
    private fun generatedVtt(): String {
        fun t(s: Int) = "%02d:%02d.000".format(s / 60, s % 60)
        val body = buildString {
            append("WEBVTT\n\n")
            for (s in 0 until 600 step 5) append("${t(s)} --> ${t(s + 4)}\nSubtitle test at ${s / 60}:${"%02d".format(s % 60)}\n\n")
        }
        return "data:text/vtt;base64," + android.util.Base64.encodeToString(body.toByteArray(), android.util.Base64.NO_WRAP)
    }

    private companion object {
        const val POSTER = "https://upload.wikimedia.org/wikipedia/commons/c/c5/Big_buck_bunny_poster_big.jpg"
        const val VTT = "https://raw.githubusercontent.com/androidx/media/release/libraries/test_data/src/test/assets/media/webvtt/typical"
    }
}
