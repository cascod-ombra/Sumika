package io.github.cascodombra.sumika.anime.tv

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Hands the video to one television, and to nobody else: it listens on the home network only, answers only
 * [client], and only for an address nobody can guess. It exists while something plays there.
 */
@OptIn(UnstableApi::class)
internal class TvServer(address: InetAddress, private val client: InetAddress) {
    private class Served(val media: TvMedia, val first: Int, val shape: TvShape, val subtitles: ByteArray?)

    private val socket = ServerSocket(0, 8, address)
    private val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val root = "http://${address.hostAddress}:${socket.localPort}/$secret"
    private val served = ConcurrentHashMap<Int, Served>()
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private var count = 0
    private val workers = ThreadPoolExecutor(0, 8, 10, TimeUnit.SECONDS, SynchronousQueue<Runnable>(), { Thread(it, "tv-server") }, { _, _ -> throw java.util.concurrent.RejectedExecutionException() })

    init {
        Thread({
            while (!socket.isClosed) {
                val connection = try { socket.accept() } catch (_: IOException) { break }
                if (connection.inetAddress != client) { connection.close(); continue }
                open += connection
                try {
                    workers.execute { connection.use { runCatching { answer(it) }.onFailure { e -> Log.d(TAG, "Connection ended: $e") } }; open -= connection }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    open -= connection
                    connection.close()
                }
            }
        }, "tv-accept").apply { isDaemon = true }.start()
    }

    /** Whether [uri] is one of ours: another phone may have taken the television. */
    fun owns(uri: String) = uri.contains(secret)

    /** Replaces what is on offer; returns the address of the video and, if any, of the subtitles. */
    @Synchronized
    fun serve(media: TvMedia, first: Int, subtitles: String?, shape: TvShape = TvShape.FIT): Pair<String, String?> {
        val n = ++count
        served.clear()
        // Whatever still hangs on the previous video.
        open.forEach { runCatching { it.close() } }
        served[n] = Served(media, first, shape, subtitles?.toByteArray())
        val name = when (media.mime) { "video/mp4" -> "video.mp4"; "video/x-matroska" -> "video.mkv"; "video/webm" -> "video.webm"; else -> "video.ts" }
        return "$root/$n/$name" to subtitles?.let { "$root/$n/video.srt" }
    }

    fun close() {
        runCatching { socket.close() }
        served.clear()
        open.forEach { runCatching { it.close() } }
        workers.shutdown()
    }

    private fun answer(connection: Socket) {
        connection.soTimeout = 15_000
        // The last bytes of a piece do not wait for the next one.
        connection.tcpNoDelay = true
        val input = BufferedInputStream(connection.getInputStream())
        val request = TvHttp.readLine(input).split(' ')
        val headers = TvHttp.readHeaders(input)
        val out = connection.getOutputStream()
        val path = request.getOrNull(1).orEmpty().substringBefore('?').removePrefix("http://").let { if (it.startsWith("/")) it else "/" + it.substringAfter('/', "") }.split('/')
        val item = path.getOrNull(2)?.toIntOrNull()?.takeIf { path[1] == secret }?.let { served[it] }
        val onlyHeaders = request[0] == "HEAD"
        if (item == null) return out.head("404 Not Found", "Content-Length: 0")
        if (!onlyHeaders && request[0] != "GET") return out.head("405 Method Not Allowed", "Content-Length: 0")
        if (path.last().endsWith(".srt")) {
            val text = item.subtitles ?: return out.head("404 Not Found", "Content-Length: 0")
            out.head("200 OK", "Content-Type: text/srt; charset=utf-8", "Content-Length: ${text.size}")
            if (!onlyHeaders) out.write(text)
            return
        }
        val common = buildList {
            add("Content-Type: ${item.media.mime}")
            add("transferMode.dlna.org: Streaming")
            add("contentFeatures.dlna.org: ${dlnaFeatures(item.media)}")
            // Samsung asks for the subtitles this way.
            if (item.subtitles != null) add("CaptionInfo.sec: $root/${path[2]}/video.srt")
        }.toTypedArray()
        when (val media = item.media) {
            is TvMedia.Parts -> {
                out.head("200 OK", *common, "Accept-Ranges: none")
                if (!onlyHeaders) parts(media, item.first, item.shape, out)
            }
            is TvMedia.File -> file(media, headers["range"], common, onlyHeaders, out)
        }
        out.flush()
    }

    private fun parts(media: TvMedia.Parts, first: Int, shape: TvShape, out: OutputStream) {
        // Small phones give an app little memory.
        val ahead = Ahead(minOf(AHEAD_PARTS, Runtime.getRuntime().maxMemory() / 8))
        val since = System.nanoTime()
        var sent = 0L
        val sourceMs = AtomicLong()
        try {
            ahead.run({ put -> media.forEachFrom(first, shape, { get ->
                patiently(ahead) { val asked = System.nanoTime(); get().also { sourceMs.addAndGet((System.nanoTime() - asked) / 1_000_000) } }
            }, put) }) { out.write(it); sent += it.size }
        } finally {
            // Numbers only: this is how a stutter on the television is told from one of the source.
            Log.i(TAG, "Sent ${sent / 1024} KB in ${(System.nanoTime() - since) / 1_000_000} ms, source $sourceMs ms, ${ahead.gaps} gaps, ${ahead.waitedMs} ms without anything to send")
        }
    }

    private fun file(media: TvMedia.File, range: String?, common: Array<String>, onlyHeaders: Boolean, out: OutputStream) {
        val total = media.length
        if (total == C.LENGTH_UNSET.toLong()) {
            out.head("200 OK", *common, "Accept-Ranges: none")
            if (!onlyHeaders) copy(media, 0, C.LENGTH_UNSET.toLong(), out)
            return
        }
        val asked = parseRange(range, total)
        if (asked != null && asked.isEmpty()) return out.head("416 Range Not Satisfiable", "Content-Range: bytes */$total", "Content-Length: 0")
        val span = asked ?: 0 until total
        val size = span.last - span.first + 1
        if (asked == null) out.head("200 OK", *common, "Accept-Ranges: bytes", "Content-Length: $size")
        else out.head("206 Partial Content", *common, "Accept-Ranges: bytes", "Content-Range: bytes ${span.first}-${span.last}/$total", "Content-Length: $size")
        if (!onlyHeaders) copy(media, span.first, size, out)
    }

    private fun copy(media: TvMedia.File, from: Long, length: Long, out: OutputStream) {
        val ahead = Ahead(AHEAD_FILE)
        ahead.run({ put -> read(media, from, length, ahead, put) }) { out.write(it) }
    }

    /** Goes on from where it was when the source drops the line. */
    private fun read(media: TvMedia.File, from: Long, length: Long, ahead: Ahead, put: (ByteArray) -> Unit) {
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        var failures = 0
        while (length < 0 || done < length) {
            val source = media.factory.createDataSource()
            try {
                source.open(media.spec.subrange(from + done, if (length < 0) C.LENGTH_UNSET.toLong() else length - done))
                while (true) {
                    val n = source.read(buffer, 0, buffer.size)
                    if (n == C.RESULT_END_OF_INPUT) return
                    put(buffer.copyOf(n))
                    done += n
                    failures = 0
                }
            } catch (e: IOException) {
                if (ahead.stopped || ++failures > RETRIES || socket.isClosed) throw e
                Thread.sleep(1_000L * failures)
            } finally {
                runCatching { source.close() }
            }
        }
    }

    private fun <T> patiently(ahead: Ahead, block: () -> T): T {
        var failures = 0
        while (true) {
            try { return block() } catch (e: IOException) {
                if (e is TvUnsupported || e is NotMixable || ahead.stopped || ++failures > RETRIES || socket.isClosed) throw e
                Thread.sleep(1_000L * failures)
            }
        }
    }

    private fun OutputStream.head(status: String, vararg lines: String) {
        write(("HTTP/1.1 $status\r\n" + lines.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n").toByteArray())
    }

    internal companion object {
        private const val TAG = "TvServer"
        private const val RETRIES = 4

        /** Half a minute or more of a stream at 1080p. */
        private const val AHEAD_PARTS = 24L * 1024 * 1024

        /** Less: a television often drops a file to ask for another point of it. */
        private const val AHEAD_FILE = 8L * 1024 * 1024

        /** What a DLNA player is told: whether bytes can be asked for (OP) and that this is a stream. */
        fun dlnaFeatures(media: TvMedia): String {
            val seekable = media is TvMedia.File && media.length != C.LENGTH_UNSET.toLong()
            return "DLNA.ORG_OP=${if (seekable) "01" else "00"};DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        }

        /** Null = no usable range, send everything; empty = outside the file. */
        fun parseRange(header: String?, total: Long): LongRange? {
            val text = header?.trim()?.takeIf { it.startsWith("bytes=") && ',' !in it }?.removePrefix("bytes=") ?: return null
            val from = text.substringBefore('-').trim()
            val to = text.substringAfter('-', "").trim()
            if (from.isEmpty()) {
                val last = to.toLongOrNull() ?: return null
                return if (last <= 0) LongRange.EMPTY else (total - last).coerceAtLeast(0) until total
            }
            val start = from.toLongOrNull() ?: return null
            val end = if (to.isEmpty()) total - 1 else minOf(to.toLongOrNull() ?: return null, total - 1)
            return if (start >= total || end < start) LongRange.EMPTY else start..end
        }

        fun didl(title: String, media: TvMedia, video: String, subtitles: String?): String = buildString {
            append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:sec=\"http://www.sec.co.kr/\">")
            append("<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>${escapeXml(title)}</dc:title><upnp:class>object.item.videoItem</upnp:class>")
            val size = (media as? TvMedia.File)?.length?.takeIf { it > 0 }?.let { " size=\"$it\"" }.orEmpty()
            append("<res protocolInfo=\"http-get:*:${media.mime}:${dlnaFeatures(media)}\"$size>${escapeXml(video)}</res>")
            if (subtitles != null) {
                val s = escapeXml(subtitles)
                append("<res protocolInfo=\"http-get:*:text/srt:*\">$s</res><sec:CaptionInfo sec:type=\"srt\">$s</sec:CaptionInfo><sec:CaptionInfoEx sec:type=\"srt\">$s</sec:CaptionInfoEx>")
            }
            append("</item></DIDL-Lite>")
        }
    }
}
