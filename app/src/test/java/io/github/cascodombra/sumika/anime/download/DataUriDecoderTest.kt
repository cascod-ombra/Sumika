package io.github.cascodombra.sumika.anime.download

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class DataUriDecoderTest {
    @Test
    fun decodesBase64DataUri() {
        val vtt = "WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nHello world\n"
        val encoded = Base64.getEncoder().encodeToString(vtt.toByteArray(Charsets.UTF_8))
        val parsed = parseDataUri("data:text/vtt;base64,$encoded")

        assertEquals("text/vtt", parsed.mediaType)
        assertEquals(vtt, parsed.bytes.toString(Charsets.UTF_8))
        assertEquals(vtt, decodeDataUri("data:text/vtt;base64,$encoded").toString(Charsets.UTF_8))
    }

    @Test
    fun decodesBase64WithCharsetWhitespaceAndUppercaseScheme() {
        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nCiao!\n"
        val encoded = Base64.getEncoder().encodeToString(vtt.toByteArray(Charsets.UTF_8))
            .chunked(12)
            .joinToString("\n ")
        val parsed = parseDataUri("DATA:text/vtt;charset=utf-8;BASE64,$encoded")

        assertEquals("text/vtt", parsed.mediaType)
        assertEquals(vtt, parsed.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun decodesPercentEncodedDataUriPreservingPlusUtf8AndHash() {
        val uri = "data:text/vtt;charset=UTF-8,WEBVTT%0A%0A%23cue1%0A00%3A00%3A00.000%20--%3E%2000%3A00%3A02.000%0A1+1=2%20caf%C3%A9%20#fff"
        val parsed = parseDataUri(uri)

        assertEquals("text/vtt", parsed.mediaType)
        assertEquals(
            "WEBVTT\n\n#cue1\n00:00:00.000 --> 00:00:02.000\n1+1=2 café #fff",
            parsed.bytes.toString(Charsets.UTF_8),
        )
    }

    @Test
    fun handlesEmptyMediaTypeAndLiteralMalformedPercent() {
        val plain = parseDataUri("data:,100%25%20ready%20(50% ok)")
        assertNull(plain.mediaType)
        assertEquals("100% ready (50% ok)", plain.bytes.toString(Charsets.UTF_8))

        val b64 = parseDataUri("data:;base64,${Base64.getEncoder().encodeToString("WEBVTT".toByteArray())}")
        assertNull(b64.mediaType)
        assertEquals("WEBVTT", b64.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun decodesPercentEncodedBase64Payload() {
        val vtt = "WEBVTT\n\nA\n"
        val b64 = Base64.getEncoder().encodeToString(vtt.toByteArray(Charsets.UTF_8))
            .replace("=", "%3D")
            .replace("+", "%2B")
            .replace("/", "%2F")
        assertEquals(vtt, decodeDataUri("data:text/vtt;base64,$b64").toString(Charsets.UTF_8))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonDataScheme() {
        parseDataUri("https://example.com/sub.vtt")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMissingComma() {
        parseDataUri("data:text/vtt;base64")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidBase64() {
        parseDataUri("data:text/vtt;base64,!!!not-base64!!!")
    }

    @Test
    fun mapsSubtitleMediaTypes() {
        assertEquals(MimeTypes.TEXT_VTT, subtitleMimeFromMediaType("text/vtt"))
        assertEquals(MimeTypes.TEXT_VTT, subtitleMimeFromMediaType(null))
        assertEquals(MimeTypes.APPLICATION_SUBRIP, subtitleMimeFromMediaType("application/x-subrip"))
        assertEquals(MimeTypes.TEXT_SSA, subtitleMimeFromMediaType("text/x-ssa"))
        assertEquals(MimeTypes.APPLICATION_TTML, subtitleMimeFromMediaType("application/ttml+xml"))
    }
}
