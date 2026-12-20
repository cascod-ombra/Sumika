package io.github.cascodombra.sumika.anime.download

import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.drm.DrmSession
import androidx.media3.exoplayer.drm.UnsupportedDrmException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import sun.misc.Unsafe
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException

@OptIn(UnstableApi::class)
class DownloadRetryTest {
    private val unsafe: Unsafe by lazy {
        Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
    }

    private fun dummyDataSpec(): DataSpec = unsafe.allocateInstance(DataSpec::class.java) as DataSpec

    private fun httpCodeException(code: Int): HttpDataSource.InvalidResponseCodeException =
        HttpDataSource.InvalidResponseCodeException(
            code,
            "HTTP $code",
            null,
            emptyMap(),
            dummyDataSpec(),
            ByteArray(0),
        )

    @Test
    fun backoffScheduleMatchesSpec() {
        assertArrayEquals(
            longArrayOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L),
            DOWNLOAD_RETRY_BACKOFFS_MS,
        )
    }

    @Test
    fun retriesTimeoutAndSocketClosed() {
        val timeout = SocketTimeoutException("timeout")
        val wrappedTimeout = HttpDataSource.HttpDataSourceException(
            timeout,
            dummyDataSpec(),
            HttpDataSource.HttpDataSourceException.TYPE_READ,
        )
        val socketClosed = SocketException("Socket closed")
        val wrappedSocketClosed = HttpDataSource.HttpDataSourceException(
            socketClosed,
            dummyDataSpec(),
            HttpDataSource.HttpDataSourceException.TYPE_READ,
        )

        assertTrue(isRetryableDownloadError(timeout))
        assertTrue(isRetryableDownloadError(wrappedTimeout))
        assertTrue(isRetryableDownloadError(socketClosed))
        assertTrue(isRetryableDownloadError(wrappedSocketClosed))
    }

    @Test
    fun retries408And429And500ButNot404OrOther4xx() {
        assertFalse(isRetryableDownloadError(httpCodeException(404)))
        assertFalse(isRetryableDownloadError(IOException("wrapped", httpCodeException(404))))
        assertFalse(isRetryableDownloadError(httpCodeException(400)))
        assertFalse(isRetryableDownloadError(httpCodeException(401)))
        assertFalse(isRetryableDownloadError(httpCodeException(403)))
        assertFalse(isRetryableDownloadError(httpCodeException(410)))

        assertTrue(isRetryableDownloadError(httpCodeException(408)))
        assertTrue(isRetryableDownloadError(httpCodeException(429)))
        assertTrue(isRetryableDownloadError(httpCodeException(500)))
        assertTrue(isRetryableDownloadError(httpCodeException(503)))
    }

    @Test
    fun doesNotRetryCancellationOrInterruption() {
        assertFalse(isRetryableDownloadError(CancellationException("cancelled")))
        assertFalse(isRetryableDownloadError(InterruptedException("interrupted")))
        assertFalse(isRetryableDownloadError(IOException("wrapped", CancellationException("cancelled"))))
        assertFalse(isRetryableDownloadError(IOException("wrapped", InterruptedException("interrupted"))))
    }

    @Test
    fun doesNotRetryDrmOrUnsupportedOrMalformedErrors() {
        assertFalse(isRetryableDownloadError(IllegalStateException("DRM-protected streams are not supported")))
        assertFalse(isRetryableDownloadError(UnsupportedOperationException("unsupported")))
        assertFalse(isRetryableDownloadError(UnsupportedDrmException(UnsupportedDrmException.REASON_UNSUPPORTED_SCHEME)))
        assertFalse(isRetryableDownloadError(IOException("wrapped", DrmSession.DrmSessionException(RuntimeException("drm"), 6000))))
        assertFalse(isRetryableDownloadError(ParserException.createForMalformedManifest("bad mpd", null)))
        assertFalse(isRetryableDownloadError(HttpDataSource.CleartextNotPermittedException(IOException("cleartext"), dummyDataSpec())))
        assertFalse(isRetryableDownloadError(HttpDataSource.InvalidContentTypeException("text/html", dummyDataSpec())))
    }
}
