package io.github.cascodombra.sumika.anime.tv

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.io.IOException
import java.math.BigInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Why a video cannot go to a television as it is. */
enum class TvObstacle { FORMAT, SEPARATE_AUDIO, PROTECTED, LIVE }

internal class TvUnsupported(val why: TvObstacle) : IOException(why.name)

/** One piece of a stream, in the order it is watched. */
@OptIn(UnstableApi::class)
internal class TvPart(val spec: DataSpec, val startMs: Long, val key: Uri?, val iv: String?)

/** A video in a form a television can play, read through the player's own client, headers and caches. */
@OptIn(UnstableApi::class)
internal sealed class TvMedia(val factory: DataSource.Factory, val mime: String) {
    /** A single file: the television asks for the bytes it wants. */
    class File(factory: DataSource.Factory, val spec: DataSpec, val length: Long, mime: String) : TvMedia(factory, mime)

    /** A stream in pieces (HLS), sent as one long MPEG-TS. To seek, a new one starts at another piece. */
    class Parts(factory: DataSource.Factory, val parts: List<TvPart>, val durationMs: Long) : TvMedia(factory, "video/mpeg") {
        private val keys = HashMap<Uri, ByteArray>()

        fun indexAt(ms: Long): Int = parts.indexOfLast { it.startMs <= ms }.coerceAtLeast(0)

        /** The whole piece, decrypted and starting on a packet. */
        fun read(part: TvPart): ByteArray {
            val raw = readAll(factory, part.spec)
            val plain = if (part.key == null) raw else decrypt(raw, key(part.key), part.iv)
            val start = tsStart(plain)
            if (start < 0) throw TvUnsupported(TvObstacle.FORMAT)
            return if (start == 0) plain else plain.copyOfRange(start, plain.size)
        }

        private fun key(uri: Uri): ByteArray = synchronized(keys) { keys[uri] } ?: readAll(factory, DataSpec(uri)).also { synchronized(keys) { keys[uri] = it } }
    }

    companion object {
        /**
         * Looks at the video and prepares it. [streamKeys] are the renditions of a download: only those are on the phone.
         * Blocks.
         */
        fun open(factory: DataSource.Factory, spec: DataSpec, streamKeys: List<StreamKey> = emptyList(), maxHeight: Int = MAX_HEIGHT): TvMedia {
            val source = factory.createDataSource()
            val head = ByteArray(HEAD_BYTES)
            var read = 0
            val length: Long
            val uri: Uri
            try {
                length = source.open(spec)
                uri = source.uri ?: spec.uri
                while (read < head.size) {
                    val n = source.read(head, read, head.size - read)
                    if (n == C.RESULT_END_OF_INPUT) break
                    read += n
                }
            } finally {
                runCatching { source.close() }
            }
            val start = head.copyOf(read)
            if (String(start, 0, minOf(read, 64), Charsets.UTF_8).removePrefix("\uFEFF").trimStart().startsWith("#EXTM3U")) {
                return hls(factory, uri, readAll(factory, spec), streamKeys, maxHeight)
            }
            return File(factory, spec, length, fileMime(start) ?: throw TvUnsupported(TvObstacle.FORMAT))
        }

        private fun hls(factory: DataSource.Factory, uri: Uri, text: ByteArray, streamKeys: List<StreamKey>, maxHeight: Int): Parts {
            var playlist = HlsPlaylistParser().parse(uri, text.inputStream())
            if (playlist is HlsMultivariantPlaylist) {
                val main = if (streamKeys.isEmpty()) playlist else playlist.copy(streamKeys)
                val variant = pickVariant(main.variants, maxHeight) ?: throw TvUnsupported(TvObstacle.FORMAT)
                if (audioIsApart(main, variant)) throw TvUnsupported(TvObstacle.SEPARATE_AUDIO)
                val address = UriUtil.resolveToUri(main.baseUri, variant.url.toString())
                playlist = HlsPlaylistParser(main, null).parse(address, readAll(factory, DataSpec(address)).inputStream())
            }
            val media = playlist as? HlsMediaPlaylist ?: throw TvUnsupported(TvObstacle.FORMAT)
            if (!media.hasEndTag) throw TvUnsupported(TvObstacle.LIVE)
            if (media.protectionSchemes != null || media.segments.any { it.drmInitData != null }) throw TvUnsupported(TvObstacle.PROTECTED)
            // Pieces of MP4 (fMP4) need the header in front and most televisions refuse them that way.
            if (media.segments.isEmpty() || media.segments.any { it.initializationSegment != null }) throw TvUnsupported(TvObstacle.FORMAT)
            val parts = media.segments.map { s ->
                TvPart(
                    DataSpec.Builder().setUri(UriUtil.resolveToUri(media.baseUri, s.url)).setPosition(s.byteRangeOffset).setLength(s.byteRangeLength).build(),
                    s.relativeStartTimeUs / 1000,
                    s.fullSegmentEncryptionKeyUri?.let { UriUtil.resolveToUri(media.baseUri, it) },
                    s.encryptionIV,
                )
            }
            return Parts(factory, parts, media.durationUs / 1000).also { it.read(parts[0]) }
        }

        /** The sharpest one a television surely plays: H.264, up to [maxHeight]. */
        fun pickVariant(all: List<HlsMultivariantPlaylist.Variant>, maxHeight: Int): HlsMultivariantPlaylist.Variant? {
            val known = all.filter { v -> v.format.codecs.let { it == null || it.contains("avc") } }.ifEmpty { all }
            val fitting = known.filter { it.format.height <= maxHeight }.ifEmpty { listOfNotNull(known.minByOrNull { it.format.height }) }
            return fitting.maxWithOrNull(compareBy({ it.format.height }, { it.format.bitrate }))
        }

        /** Sound in a playlist of its own: the television would play the picture alone. */
        private fun audioIsApart(main: HlsMultivariantPlaylist, variant: HlsMultivariantPlaylist.Variant): Boolean {
            val group = main.audios.filter { it.groupId == variant.audioGroupId }
            return group.isNotEmpty() && group.all { it.url != null }
        }

        fun fileMime(head: ByteArray): String? = when {
            head.size >= 12 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "video/mp4"
            head.size >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() ->
                if (String(head, 0, minOf(head.size, 64), Charsets.ISO_8859_1).contains("webm")) "video/webm" else "video/x-matroska"
            tsStart(head) == 0 -> "video/mpeg"
            else -> null
        }

        /** First MPEG-TS packet. Some servers hide the pieces behind a fake picture. -1 = not MPEG-TS. */
        fun tsStart(bytes: ByteArray): Int {
            val last = minOf(bytes.size - 2 * TS_PACKET - 1, MAX_JUNK)
            for (i in 0..last) {
                if (bytes[i] == TS_SYNC && bytes[i + TS_PACKET] == TS_SYNC && bytes[i + 2 * TS_PACKET] == TS_SYNC) return i
            }
            return -1
        }

        fun decrypt(bytes: ByteArray, key: ByteArray, iv: String?): ByteArray {
            val number = BigInteger((iv ?: "0").removePrefix("0x").removePrefix("0X"), 16).toByteArray().takeLast(16).toByteArray()
            val vector = ByteArray(16).also { number.copyInto(it, 16 - number.size) }
            return Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(vector))
                doFinal(bytes)
            }
        }

        fun readAll(factory: DataSource.Factory, spec: DataSpec): ByteArray = DataSourceInputStream(factory.createDataSource(), spec).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > MAX_PART) throw TvUnsupported(TvObstacle.FORMAT)
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }

        private const val MAX_HEIGHT = 1080
        private const val HEAD_BYTES = 1024
        private const val TS_PACKET = 188
        private const val TS_SYNC: Byte = 0x47
        private const val MAX_JUNK = 64 * 1024
        private const val MAX_PART = 64 * 1024 * 1024
    }
}
