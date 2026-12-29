package io.github.cascodombra.sumika.anime.tv

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.io.IOException
import java.math.BigInteger
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Why a video cannot go to a television as it is. */
enum class TvObstacle { FORMAT, SEPARATE_AUDIO, PROTECTED, LIVE }

internal class TvUnsupported(val why: TvObstacle) : IOException(why.name)

/** One piece of a stream, in the order it is watched. */
@OptIn(UnstableApi::class)
internal class TvPart(val spec: DataSpec, val span: TsSpan, val key: Uri?, val iv: String?) {
    val startMs get() = span.startMs
}

/** A sound that comes on its own, next to the video. */
@OptIn(UnstableApi::class)
internal class TvSound(val spec: DataSpec, val language: String)

/** A video in a form a television can play, read through the player's own client, headers and caches. */
@OptIn(UnstableApi::class)
internal sealed class TvMedia(val factory: DataSource.Factory, val mime: String) {
    /** Each read takes its links, headers and keys from the same copy. */
    @Volatile var current: TvMedia = this
        private set

    fun takeOver(fresh: TvMedia): Boolean {
        val same = when (this) {
            is File -> fresh is File && length > 0 && length == fresh.length && mime == fresh.mime
            is Parts -> fresh is Parts && match(parts, fresh.parts) && match(sound, fresh.sound)
        }
        if (same) current = fresh.current
        return same
    }

    private fun match(a: List<TvPart>, b: List<TvPart>) = a.size == b.size && a.indices.all { i ->
        kotlin.math.abs(a[i].startMs - b[i].startMs) <= 50 && kotlin.math.abs(a[i].span.endMs - b[i].span.endMs) <= 50
    }

    /** A single file: the television asks for the bytes it wants. */
    class File(factory: DataSource.Factory, val spec: DataSpec, val length: Long, mime: String) : TvMedia(factory, mime)

    /**
     * A stream in pieces (HLS), sent as one long MPEG-TS. To seek, a new one starts at another piece. [sound] is there
     * when it comes in pieces of its own, to put among those of the video. [audio] are the sounds there are to choose
     * from, [texts] the subtitles that come with the stream.
     */
    class Parts(
        factory: DataSource.Factory,
        val parts: List<TvPart>,
        val durationMs: Long,
        val sound: List<TvPart> = emptyList(),
        val audio: List<TvTrack> = emptyList(),
        val texts: List<TvText> = emptyList(),
    ) : TvMedia(factory, "video/mpeg") {
        private val keys = HashMap<Uri, ByteArray>()

        /** How wide the picture is for its height; null if its shape cannot be changed. Known after [check]. */
        var aspect: Double? = null
            private set

        fun indexAt(ms: Long): Int = parts.indexOfLast { it.startMs <= ms }.coerceAtLeast(0)

        /** The piece that starts closest to [ms]: from the one before, ten seconds further could be none at all. */
        fun indexNear(ms: Long): Int = parts.indices.minBy { kotlin.math.abs(parts[it].startMs - ms) }

        /**
         * Gives the pieces from [first] on as the television must get them. [patiently] tries again what does not load; it
         * is called from several threads.
         */
        fun forEachFrom(first: Int, shape: TvShape, patiently: (() -> ByteArray) -> ByteArray, send: (ByteArray) -> Unit) {
            Together(parts.size, AT_ONCE) { i, slowDown -> patiently { slowerAfter(slowDown) { (current as Parts).run { read(parts[i]) } } } }.use { pictures ->
                Together(sound.size, AT_ONCE) { i, slowDown -> patiently { slowerAfter(slowDown) { (current as Parts).run { plain(sound[i]) } } } }.use { sounds ->
                    val mixer = if (sound.isEmpty()) null else mixer(first, sounds::get)
                    val shaper = TsShape(shape)
                    for (i in first until parts.size) {
                        val video = pictures[i]
                        send(shaper.apply(mixer?.mix(video, parts[i].span, last = i == parts.lastIndex) ?: video))
                    }
                }
            }
        }

        private fun slowerAfter(slowDown: () -> Unit, get: () -> ByteArray) = try { get() } catch (e: IOException) { slowDown(); throw e }

        private fun mixer(first: Int, piece: (Int) -> ByteArray) = TsMixer(sound.map { it.span }, parts[first].startMs, piece)

        /** Fails if this cannot go to a television. */
        fun check() {
            val video = read(parts[0])
            // A stream too odd for this still plays as it is.
            aspect = runCatching { TsShape.aspect(video) }.getOrNull()
            if (sound.isEmpty()) return
            try { mixer(0) { plain(sound[it]) }.mix(video, parts[0].span) } catch (e: NotMixable) {
                Log.w("TvMedia", "The sound cannot go with the video: ${e.message}")
                throw TvUnsupported(TvObstacle.SEPARATE_AUDIO)
            }
        }

        private fun plain(part: TvPart): ByteArray = readAll(factory, part.spec).let { if (part.key == null) it else decrypt(it, key(part.key), part.iv) }

        /** The whole piece, decrypted and starting on a packet. */
        fun read(part: TvPart): ByteArray {
            val plain = plain(part)
            val start = tsStart(plain)
            if (start < 0) throw TvUnsupported(TvObstacle.FORMAT)
            return if (start == 0) plain else plain.copyOfRange(start, plain.size)
        }

        private fun key(uri: Uri): ByteArray = synchronized(keys) { keys[uri] } ?: readAll(factory, DataSpec(uri)).also { synchronized(keys) { keys[uri] = it } }
    }

    companion object {
        /**
         * Looks at the video and prepares it. [streamKeys] are the renditions of a download: only those are on the phone.
         * [sounds] are those that come next to the video, [language] the one wanted and
         * [picked] the name of the one chosen now. [lengthOf] is asked when the source does not say how long
         * a file is, as for a download: without it a television cannot move inside the video. Blocks.
         */
        fun open(
            factory: DataSource.Factory,
            spec: DataSpec,
            streamKeys: List<StreamKey> = emptyList(),
            maxHeight: Int = MAX_HEIGHT,
            sounds: List<TvSound> = emptyList(),
            language: String? = null,
            picked: String? = null,
            lengthOf: () -> Long = { C.LENGTH_UNSET.toLong() },
        ): TvMedia {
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
                return hls(factory, uri, readAll(factory, spec), streamKeys, maxHeight, sounds, language, picked)
            }
            // A single file has no room for another sound.
            if (sounds.isNotEmpty()) throw TvUnsupported(TvObstacle.SEPARATE_AUDIO)
            val mime = fileMime(start) ?: throw TvUnsupported(TvObstacle.FORMAT)
            return File(factory, spec, if (length > 0) length else lengthOf(), mime)
        }

        /** A sound that can go with the video; without [spec] it is already inside. */
        private class Choice(val name: String?, val language: String?, val spec: DataSpec?)

        private fun hls(
            factory: DataSource.Factory, uri: Uri, text: ByteArray, streamKeys: List<StreamKey>, maxHeight: Int,
            sounds: List<TvSound>, language: String?, picked: String?,
        ): Parts {
            val choices = ArrayList<Choice>()
            var chosen = -1
            var texts = emptyList<TvText>()
            var main: HlsMultivariantPlaylist? = null
            var playlist = HlsPlaylistParser().parse(uri, text.inputStream())
            if (playlist is HlsMultivariantPlaylist) {
                main = if (streamKeys.isEmpty()) playlist else playlist.copy(streamKeys)
                val base = main.baseUri
                val variant = pickVariant(main.variants, maxHeight) ?: throw TvUnsupported(TvObstacle.FORMAT)
                val address = UriUtil.resolveToUri(base, variant.url.toString())
                playlist = HlsPlaylistParser(main, null).parse(address, readAll(factory, DataSpec(address)).inputStream())
                val own = main.audios.filter { it.groupId == variant.audioGroupId }
                own.forEach { a -> choices += Choice(a.format.label ?: a.name, a.format.language, a.url?.let { DataSpec(UriUtil.resolveToUri(base, it.toString())) }) }
                chosen = pickSound(own.map { it.format }, language)
                texts = main.subtitles.filter { variant.subtitleGroupId == null || it.groupId == variant.subtitleGroupId }.mapNotNull { t ->
                    val from = t.url?.let { UriUtil.resolveToUri(base, it.toString()) } ?: return@mapNotNull null
                    TvText(t.format.label ?: t.name, t.format.language, t.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) { subtitles(factory, from) }
                }
            }
            val (parts, durationMs) = pieces(playlist)
            if (sounds.isNotEmpty()) {
                if (choices.isEmpty() && TsMixer.hasSound(Parts(factory, parts, durationMs).read(parts[0]))) choices += Choice(null, null, null)
                val wanted = sounds.indexOfFirst { TvTracks.sameLanguage(it.language, language) }
                // Without a preference the sound inside the video wins, if there is one.
                if (wanted >= 0) chosen = choices.size + wanted else if (chosen < 0) chosen = 0
                sounds.forEach { choices += Choice(it.language, it.language, it.spec) }
            }
            val labels = TvTracks.labels(choices.map { it.name to it.language })
            if (picked != null && picked in labels) chosen = labels.indexOf(picked)
            val spec = choices.getOrNull(chosen)?.spec
            val sound = if (spec == null) emptyList() else pieces(factory, spec, main.takeIf { sounds.none { it.spec === spec } })
            return Parts(factory, parts, durationMs, sound, choices.mapIndexed { i, c -> TvTrack(labels[i], c.language, i == chosen) }, texts).also { it.check() }
        }

        /** Subtitles that come in pieces like the video, as one text. */
        private fun subtitles(factory: DataSource.Factory, uri: Uri): String? {
            val list = HlsPlaylistParser().parse(uri, readAll(factory, DataSpec(uri)).inputStream()) as? HlsMediaPlaylist ?: return null
            if (list.segments.isEmpty() || list.segments.any { it.fullSegmentEncryptionKeyUri != null || it.initializationSegment != null }) return null
            return list.segments.map { s ->
                DataSpec.Builder().setUri(UriUtil.resolveToUri(list.baseUri, s.url)).setPosition(s.byteRangeOffset).setLength(s.byteRangeLength).build()
            }.distinct().joinToString("\n\n") { String(readAll(factory, it), Charsets.UTF_8) }
        }

        /** The pieces of a sound with a playlist of its own. */
        private fun pieces(factory: DataSource.Factory, spec: DataSpec, main: HlsMultivariantPlaylist?): List<TvPart> = try {
            val text = readAll(factory, spec).inputStream()
            pieces((if (main == null) HlsPlaylistParser() else HlsPlaylistParser(main, null)).parse(spec.uri, text)).first
        } catch (e: TvUnsupported) {
            throw if (e.why == TvObstacle.FORMAT) TvUnsupported(TvObstacle.SEPARATE_AUDIO) else e
        } catch (e: ParserException) {
            // A single file, or something else that is not in pieces.
            throw TvUnsupported(TvObstacle.SEPARATE_AUDIO)
        }

        private fun pieces(playlist: HlsPlaylist): Pair<List<TvPart>, Long> {
            val media = playlist as? HlsMediaPlaylist ?: throw TvUnsupported(TvObstacle.FORMAT)
            if (!media.hasEndTag) throw TvUnsupported(TvObstacle.LIVE)
            if (media.protectionSchemes != null || media.segments.any { it.drmInitData != null }) throw TvUnsupported(TvObstacle.PROTECTED)
            // Pieces of MP4 (fMP4) need the header in front and most televisions refuse them that way.
            if (media.segments.isEmpty() || media.segments.any { it.initializationSegment != null }) throw TvUnsupported(TvObstacle.FORMAT)
            val parts = media.segments.map { s ->
                TvPart(
                    DataSpec.Builder().setUri(UriUtil.resolveToUri(media.baseUri, s.url)).setPosition(s.byteRangeOffset).setLength(s.byteRangeLength).build(),
                    TsSpan(s.relativeStartTimeUs / 1000, (s.relativeStartTimeUs + s.durationUs) / 1000, media.discontinuitySequence + s.relativeDiscontinuitySequence),
                    s.fullSegmentEncryptionKeyUri?.let { UriUtil.resolveToUri(media.baseUri, it) },
                    s.encryptionIV,
                )
            }
            return parts to media.durationUs / 1000
        }

        /** The sharpest one a television surely plays: H.264, up to [maxHeight]. */
        fun pickVariant(all: List<HlsMultivariantPlaylist.Variant>, maxHeight: Int): HlsMultivariantPlaylist.Variant? {
            val known = all.filter { v -> v.format.codecs.let { it == null || it.contains("avc") } }.ifEmpty { all }
            val fitting = known.filter { it.format.height <= maxHeight }.ifEmpty { listOfNotNull(known.minByOrNull { it.format.height }) }
            return fitting.maxWithOrNull(compareBy({ it.format.height }, { it.format.bitrate }))
        }

        /**
         * Which of the sounds of the stream to play, or -1 without any. Same choice as on the phone: the language last
         * picked, the main one, that of the system, the first.
         */
        fun pickSound(all: List<Format>, language: String?): Int {
            fun first(which: (Format) -> Boolean) = all.indexOfFirst(which).takeIf { it >= 0 }
            return first { TvTracks.sameLanguage(it.language, language) }
                ?: first { it.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 }
                ?: first { TvTracks.sameLanguage(it.language, Locale.getDefault().language) }
                ?: if (all.isEmpty()) -1 else 0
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
        private const val AT_ONCE = 3
        private const val HEAD_BYTES = 1024
        private const val TS_PACKET = 188
        private const val TS_SYNC: Byte = 0x47
        private const val MAX_JUNK = 64 * 1024
        private const val MAX_PART = 64 * 1024 * 1024
    }
}
