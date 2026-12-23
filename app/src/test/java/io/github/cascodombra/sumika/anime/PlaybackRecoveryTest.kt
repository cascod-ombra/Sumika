package io.github.cascodombra.sumika.anime

import androidx.media3.common.PlaybackException
import eu.kanade.tachiyomi.network.SiteCheck
import eu.kanade.tachiyomi.network.SiteCheckException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class PlaybackRecoveryTest {
    @Test fun `a refused link needs a new list, a lost connection does not`() {
        for (code in listOf(401, 403, 404, 410)) {
            assertEquals(PlaybackFailure.LINK, playbackFailure(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, code))
        }
        assertEquals(PlaybackFailure.NETWORK, playbackFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null))
        assertEquals(PlaybackFailure.NETWORK, playbackFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null))
        assertEquals(PlaybackFailure.OTHER, playbackFailure(PlaybackException.ERROR_CODE_DECODING_FAILED, null))
        assertEquals(PlaybackFailure.OTHER, playbackFailure(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 500))
    }

    @Test fun `a site that wants to see a person is not a lost connection`() {
        val check = SiteCheckException(SiteCheck("example.org", "https://example.org/"))
        val code = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        assertEquals(PlaybackFailure.OTHER, playbackFailure(code, IOException(check)))
        assertEquals(PlaybackFailure.NETWORK, playbackFailure(code, IOException("reset")))
    }

    @Test fun `connection problems are found under other errors`() {
        assertTrue(isConnectionProblem(RuntimeException(IOException(UnknownHostException("x")))))
        assertFalse(isConnectionProblem(IOException("HTTP error 500")))
    }

    @Test fun `restarting stops at a point that keeps failing and starts over after progress`() {
        val resume = AutoResume(limit = 3)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, null), List(4) { resume.nextDelayMs(47_000) })
        assertNull(resume.nextDelayMs(50_000))
        assertEquals(1_000L, resume.nextDelayMs(90_000))
    }
}
