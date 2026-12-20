package io.github.cascodombra.sumika.anime.download

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadMetaTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun metaJsonRoundTrip() {
        val original = EpisodeDownloadMeta(
            episodeId = 42L,
            animeId = 7L,
            videoUrl = "https://cdn.example.com/ep42/master.m3u8",
            mime = "application/x-mpegURL",
            headers = mapOf(
                "Referer" to "https://example.com/",
                "User-Agent" to "SumikaTest/1.0",
            ),
            request = DownloadRequestMeta(
                id = "42",
                uri = "https://cdn.example.com/ep42/master.m3u8",
                mime = "application/x-mpegURL",
                streamKeys = listOf(
                    StreamKeyMeta(periodIndex = 0, groupIndex = 0, streamIndex = 2),
                    StreamKeyMeta(periodIndex = 0, groupIndex = 1, streamIndex = 0),
                ),
                customCacheKey = "ep-42-key",
            ),
            subtitles = listOf(
                SubtitleMeta(path = "/data/user/0/app/files/anime-downloads/subs/42/0.vtt", lang = "en", mime = "text/vtt"),
                SubtitleMeta(path = "/data/user/0/app/files/anime-downloads/subs/42/1.ass", lang = "ja", mime = "text/x-ssa"),
            ),
            audioTracks = listOf(
                AudioTrackMeta(url = "https://cdn.example.com/ep42/audio_jpn.m3u8", lang = "ja", mime = "application/x-mpegURL", customCacheKey = null),
            ),
            bytes = 123_456_789L,
            completedAt = 1_766_250_000_000L,
        )

        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<EpisodeDownloadMeta>(encoded)
        assertEquals(original, decoded)
    }
}
