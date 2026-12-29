package io.github.cascodombra.sumika.anime.tv

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import io.github.cascodombra.sumika.anime.PlaybackFailure
import io.github.cascodombra.sumika.anime.playbackFailure
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

/** The network has changed, and the server is being opened again. */
internal class NotListening : IOException("Not listening")

/**
 * Hands the video to one television, and to nobody else: it listens on the home network only, answers only
 * [client], and only for an address nobody can guess. It exists while something plays there.
 */
@OptIn(UnstableApi::class)
internal class TvServer(
    address: InetAddress, private val client: InetAddress,
    val internet: () -> Boolean = { true },
    private val log: (String) -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pause: (Int) -> Long = { when (it) { 1, 2, 3 -> it * 1_000L; else -> 5_000L } },
) : AutoCloseable {
    private class Served(
        val id: Int, val media: TvMedia, val first: Int, val shape: TvShape, val subtitles: ByteArray?,
        val renew: (() -> TvMedia?)?, val onTrouble: (Throwable) -> Unit, val onAskedAgain: () -> Unit,
        val lengthMs: Long, val clock: TvClock, val onJumped: (Long) -> Unit,
    ) {
        /** A stream has no bytes to ask for: a television that wants another point of it says the time. */
        val timed get() = media is TvMedia.Parts && lengthMs > 0
        /** The last time it asked for, by its own clock. */
        var askedMs = 0L
        val readers = ConcurrentHashMap.newKeySet<Connection>()
        @Volatile var finished = false
        @Volatile var fedAt = 0L
        @Volatile var brokenAt = 0L
        @Volatile var cutAt = 0L
        @Volatile var cutBytes = 0L
        var sentEnough = false

        var links = Links()
    }

    /** Seeking in the same video must not ask the site for another list. */
    private class Links {
        val renewing = ReentrantLock()
        var triedAt: Long? = null
        var failures = 0
        var reported = false
    }

    private class Connection(val socket: Socket) {
        lateinit var job: FutureTask<Unit>
        @Volatile var hungry = 0L
        @Volatile var writing = 0L
        @Volatile var cut = false
        @Volatile var sent = 0L
        /** The television has gone to another point of the stream: how this one ends says nothing. */
        @Volatile var replaced = false

        /** No write will tell us that the television left while the source was silent. */
        fun gone(): Boolean = try {
            socket.getInputStream().read() < 0
        } catch (_: SocketTimeoutException) {
            false
        } catch (_: IOException) {
            true
        }

        fun close() {
            job.cancel(true)
            socket.closeQuietly()
        }

        /** The television, not this phone, is why it ends. */
        fun leave() {
            cut = true
            close()
        }
    }

    @Volatile private var served: Served? = null
    val sending get() = served?.readers?.isNotEmpty() == true
    val finished get() = served?.finished == true
    val hungry get() = served?.readers?.map { it.hungry }?.filter { it != 0L }?.minOrNull() ?: 0L
    val fedAt get() = served?.fedAt ?: 0L
    val brokenAt get() = served?.brokenAt ?: 0L
    val cutAt get() = served?.cutAt ?: 0L
    val cutBytes get() = served?.cutBytes ?: 0L

    private val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private var home = address
    @Volatile private var socket = listen(address, 0)
    private var bound = address
    private var port = socket.localPort
    @Volatile private var root = rootOf(socket)
    @Volatile private var closed = false
    @Volatile private var heardAt = now()
    private val open = ConcurrentHashMap.newKeySet<Connection>()
    private var count = 0
    private val workers = ThreadPoolExecutor(0, 2 * MANY, 10, TimeUnit.SECONDS, SynchronousQueue<Runnable>(), { Thread(it, "tv-server") }, ThreadPoolExecutor.AbortPolicy())
    private val listener = thread(name = "tv-accept", isDaemon = true) {
        while (!closed) accept(socket)
    }

    private fun rootOf(s: ServerSocket) = "http://${s.inetAddress.hostAddress}:${s.localPort}/$secret"

    private fun listen(address: InetAddress, port: Int): ServerSocket {
        val s = ServerSocket()
        try {
            s.reuseAddress = true
            s.bind(InetSocketAddress(address, port), 8)
            s.soTimeout = 1_000
            return s
        } catch (e: IOException) {
            s.closeQuietly()
            throw e
        }
    }

    /** Keep the address the television knows whenever the phone still has it. */
    @Synchronized
    fun reopen(address: InetAddress): Boolean {
        if (closed) return false
        val old = root
        home = address
        socket.closeQuietly()
        served?.let { item ->
            synchronized(item) {
                if (item.readers.isNotEmpty()) item.brokenAt = now()
                if (item.readers.any { it.sent > AHEAD_FILE }) item.sentEnough = true
                item.readers.clear()
            }
        }
        disconnect()
        val same = bind() && old == root
        LockSupport.unpark(listener)
        return same
    }

    private fun bind(): Boolean {
        val port = if (bound == home) this.port else 0
        val next = try { listen(home, port) } catch (_: IOException) {
            if (port == 0) return false
            try { listen(home, 0) } catch (_: IOException) { return false }
        }
        bound = home
        this.port = next.localPort
        root = rootOf(next)
        socket = next
        return true
    }

    private fun accept(here: ServerSocket) {
        var wait = 100L
        while (!closed && here === socket) {
            // A read timeout does nothing for a write stuck on a lost connection. On pause, though, a television takes nothing for as long as it likes.
            val silent = now() - heardAt > STUCK_MS
            open.forEach { c ->
                val writing = c.writing
                val hungry = c.hungry
                if (silent && writing != 0L && now() - writing > STUCK_MS || hungry != 0L && now() - hungry > 3_000 && c.gone()) c.leave()
            }
            try {
                val incoming = here.accept()
                synchronized(this) {
                    if (closed || here !== socket || incoming.inetAddress != client) incoming.closeQuietly()
                    else start(incoming)
                }
                wait = 100
            } catch (_: SocketTimeoutException) {
                wait = 100
            } catch (_: IOException) {
                if (closed || here !== socket) continue
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(wait))
                synchronized(this) {
                    if (!closed && here === socket) {
                        // Some systems tear down the descriptor without marking the socket closed.
                        if (here.isClosed || wait >= 800) {
                            here.closeQuietly()
                            if (bind()) wait = 100 else wait = minOf(5_000, wait * 2)
                        } else wait *= 2
                    }
                }
            }
        }
    }

    private fun start(socket: Socket) {
        if (open.size >= MANY) open.filter { it.writing != 0L }.minByOrNull { it.writing }?.leave()
        val c = Connection(socket)
        c.job = FutureTask {
            try { socket.use { answer(c) } } catch (e: Exception) {
                if (!closed && !c.job.isCancelled) log("Connection ended: $e")
            } finally { open -= c }
        }
        open += c
        try { workers.execute(c.job) } catch (_: RejectedExecutionException) { open -= c; c.close() }
    }

    private fun disconnect() {
        open.forEach { it.close() }
        open.clear()
    }

    /** The television answers: whatever it leaves waiting, it is there. */
    fun heard() { heardAt = now() }

    /** Whether [uri] is one of ours: another phone may have taken the television. */
    fun owns(uri: String) = uri.contains(secret)

    /**
     * Replaces what is on offer; returns the address of the video and, if any, of the subtitles. With [lengthMs] a stream
     * can be asked for by time, told by the [clock] of the television; [onJumped] tells where in the episode the stream
     * then starts.
     */
    @Synchronized
    fun serve(
        media: TvMedia, first: Int, subtitles: String?, shape: TvShape = TvShape.FIT,
        renew: (() -> TvMedia?)? = null, onTrouble: (Throwable) -> Unit = {}, onAskedAgain: () -> Unit = {},
        lengthMs: Long = 0, clock: TvClock = TvClock(), onJumped: (Long) -> Unit = {},
    ): Pair<String, String?> {
        if (closed || socket.isClosed) throw NotListening()
        val n = ++count
        val previous = served
        served = null
        disconnect()
        served = Served(n, media, first, shape, subtitles?.toByteArray(), renew, onTrouble, onAskedAgain, lengthMs, clock, onJumped).also {
            if (previous?.media === media) it.links = previous.links
        }
        val name = when (media.mime) { "video/mp4" -> "video.mp4"; "video/x-matroska" -> "video.mkv"; "video/webm" -> "video.webm"; else -> "video.ts" }
        return "$root/$n/$name" to subtitles?.let { "$root/$n/video.srt" }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        served = null
        listener.interrupt()
        socket.closeQuietly()
        disconnect()
        workers.shutdownNow()
    }

    fun current(uri: String) = uri.startsWith("$root/${served?.id}/")

    private fun answer(c: Connection) {
        val connection = c.socket
        connection.soTimeout = 15_000
        // The last bytes of a piece do not wait for the next one.
        connection.tcpNoDelay = true
        val input = BufferedInputStream(connection.getInputStream())
        val request = TvHttp.readLine(input).split(' ')
        val headers = TvHttp.readHeaders(input)
        connection.soTimeout = 1
        val out = connection.getOutputStream()
        val path = request.getOrNull(1).orEmpty().substringBefore('?').removePrefix("http://").let { if (it.startsWith("/")) it else "/" + it.substringAfter('/', "") }.split('/')
        val item = path.getOrNull(2)?.toIntOrNull()?.takeIf { path[1] == secret }?.let { id -> served?.takeIf { it.id == id } }
        val onlyHeaders = request[0] == "HEAD"
        if (item == null) return out.head("404 Not Found", "Content-Length: 0")
        if (!onlyHeaders && request[0] != "GET") return out.head("405 Method Not Allowed", "Content-Length: 0")
        if (path.last().endsWith(".srt")) {
            val text = item.subtitles ?: return out.head("404 Not Found", "Content-Length: 0")
            out.head("200 OK", "Content-Type: text/srt; charset=utf-8", "Content-Length: ${text.size}")
            if (!onlyHeaders) { c.writing = now(); out.write(text) }
            return
        }
        val shift = item.clock.shift
        fun told(ms: Long) = npt((ms - shift).coerceAtLeast(0))
        val common = buildList {
            add("Content-Type: ${item.media.mime}")
            add("transferMode.dlna.org: Streaming")
            add("contentFeatures.dlna.org: ${dlnaFeatures(item.media, item.timed)}")
            // Samsung asks for the subtitles this way.
            if (item.subtitles != null) add("CaptionInfo.sec: $root/${path[2]}/video.srt")
            if (item.lengthMs > 0) {
                add("X-AvailableSeekRange: 1 npt=0-${told(item.lengthMs)}")
                if (headers["getmediainfo.sec"] == "1") add("MediaInfo.sec: SEC_Duration=${item.lengthMs};")
            }
        }
        val media = item.media
        val time = if (item.timed) parseTimeSeek(headers["timeseekrange.dlna.org"]) else null
        if (time != null && time >= item.lengthMs) return out.head("416 Range Not Satisfiable", "Content-Length: 0")
        val total = (media as? TvMedia.File)?.length ?: -1
        val range = if (total > 0) parseRange(headers["range"], total) else null
        if (range != null && range.isEmpty()) return out.head("416 Range Not Satisfiable", "Content-Range: bytes */$total", "Content-Length: 0")
        val size = if (range == null) total else range.last - range.first + 1
        val first = if (onlyHeaders) item.pieceAt(time) else begin(item, c, time)
        if (first == null) {
            out.head("503 Service Unavailable", "Retry-After: 1", "Content-Length: 0")
            if (served === item) item.onAskedAgain()
            return
        }
        val about = if (time == null) common else {
            val span = "npt=${told((media as TvMedia.Parts).parts[first].startMs)}-${told(item.lengthMs)}/${npt(item.lengthMs)}"
            common + "TimeSeekRange.dlna.org: $span" + "X-Seek-Range: $span"
        }.toTypedArray()
        try {
            when {
                total <= 0 -> out.head("200 OK", *about, "Accept-Ranges: none")
                range == null -> out.head("200 OK", *about, "Accept-Ranges: bytes", "Content-Length: $size")
                else -> out.head("206 Partial Content", *about, "Accept-Ranges: bytes", "Content-Range: bytes ${range.first}-${range.last}/$total", "Content-Length: $size")
            }
            if (onlyHeaders) return
            send(item, c, first, range?.first ?: 0, size, out)
            if (!c.replaced) if (range == null || range.last == total - 1) item.finished = true
        } finally {
            synchronized(item) {
                if (c.sent > AHEAD_FILE) item.sentEnough = true
                item.readers -= c
            }
        }
    }

    /** Early probes may overlap. Later a new stream must start where the old one left off. */
    private fun begin(item: Served, c: Connection, time: Long?): Int? {
        val first = synchronized(item) {
            // The television has only gone to other bytes of the file.
            if (item.media is TvMedia.File) item.cutAt = 0
            // A remote cuts and asks at once. A television that asks for the start much later has lost the connection.
            val lost = item.readers.isEmpty() && (item.brokenAt != 0L && now() - item.brokenAt <= 45_000 ||
                time == 0L && item.cutAt != 0L && now() - item.cutAt > 3_000)
            val jump = item.jumps(time) && !(lost && time == item.askedMs)
            if (!jump && item.media is TvMedia.Parts && item.sentEnough && item.readers.isEmpty()) return null
            if (jump) {
                item.askedMs = time ?: 0
                item.readers.forEach { it.replaced = true }
                item.readers.clear()
                item.finished = false
                item.brokenAt = 0
                item.cutAt = 0
                item.fedAt = 0
            }
            item.readers += c
            item.pieceAt(time).also { if (!jump) return it }
        }
        item.onJumped((item.media as TvMedia.Parts).parts[first].startMs)
        return first
    }

    /** "From the start" is what many say before anything has played: that is where this stream begins. */
    private fun Served.jumps(time: Long?) = time != null && (time > 0 || sentEnough)
    private fun Served.pieceAt(time: Long?) = if (time != null && jumps(time)) (media as TvMedia.Parts).indexNear(clock.asked(time)) else first

    private fun send(item: Served, c: Connection, first: Int, from: Long, length: Long, out: OutputStream) {
        val media = item.media
        val limit = if (media is TvMedia.File) AHEAD_FILE else minOf(AHEAD_PARTS, Runtime.getRuntime().maxMemory() / 8)
        val since = now()
        val sourceMs = AtomicLong()
        val ahead = Ahead(limit) { waiting ->
            if (waiting) c.hungry = now() else {
                if (now() - c.hungry > 3_000 && !c.replaced) item.fedAt = now()
                c.hungry = 0
            }
        }
        try {
            ahead.run({ put ->
                when (media) {
                    is TvMedia.File -> read(item, from, length, ahead, put)
                    is TvMedia.Parts -> media.forEachFrom(first, item.shape, { get ->
                        patiently(item, ahead) { val asked = now(); get().also { sourceMs.addAndGet(now() - asked) } }
                    }, put)
                }
            }) { bytes ->
                var offset = 0
                while (offset < bytes.size) {
                    val n = minOf(bytes.size - offset, 64 * 1024)
                    c.writing = now()
                    out.write(bytes, offset, n)
                    c.writing = 0
                    c.sent += n
                    offset += n
                }
            }
        } catch (e: Exception) {
            synchronized(item) {
                val elsewhere = c.replaced || media is TvMedia.File && item.readers.any { it !== c }
                if (!c.cut && c.writing == 0L) { if (!c.replaced) item.brokenAt = now() }
                else if (!elsewhere) { item.cutBytes = c.sent; item.cutAt = now() }
            }
            throw e
        } finally {
            // Numbers only: a stutter of the television or of the source?
            if (media is TvMedia.Parts) log("Sent ${c.sent / 1024} KB in ${now() - since} ms, source $sourceMs ms, ${ahead.gaps} gaps, ${ahead.waitedMs} ms without anything to send")
        }
    }

    /** Goes on from the first byte not yet handed to Ahead, also after a short answer. */
    private fun read(item: Served, from: Long, length: Long, ahead: Ahead, put: (ByteArray) -> Unit) {
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        patiently(item, ahead, progress = { done }) {
            val media = item.media.current as TvMedia.File
            val source = media.factory.createDataSource()
            try {
                source.open(media.spec.subrange(from + done, if (length <= 0) C.LENGTH_UNSET.toLong() else length - done))
                while (length <= 0 || done < length) {
                    val n = source.read(buffer, 0, if (length <= 0) buffer.size else minOf(buffer.size.toLong(), length - done).toInt())
                    if (n == C.RESULT_END_OF_INPUT && length <= 0) break
                    if (n <= 0) throw EOFException()
                    put(buffer.copyOf(n))
                    done += n
                }
            } finally {
                try { source.close() } catch (_: IOException) { }
            }
        }
    }

    private fun <T> patiently(item: Served, ahead: Ahead, progress: () -> Long = { 0L }, block: () -> T): T {
        var failures = 0
        while (served === item && !ahead.stopped && !Thread.currentThread().isInterrupted) {
            val before = progress()
            val links = item.media.current
            try { return block() } catch (e: IOException) {
                if (e is TvUnsupported || e is NotMixable || ahead.stopped || served !== item) throw e
                if (before != progress()) failures = 0
                failures++
                if (item.renew != null && (playbackFailure(0, e) == PlaybackFailure.LINK || failures >= RETRIES && internet())) {
                    renew(item, links, ahead, e)
                    if (links !== item.media.current) { failures = 0; continue }
                }
                Thread.sleep(pause(failures))
            }
        }
        throw InterruptedException()
    }

    /** Only the readers of this video wait for a fresh list. A seek or close can still interrupt them. */
    private fun renew(item: Served, links: TvMedia, ahead: Ahead, why: IOException) {
        val list = item.links
        list.renewing.lockInterruptibly()
        try {
            if (served !== item || ahead.stopped || links !== item.media.current || list.reported) return
            if (list.triedAt?.let { now() - it < 20_000 } == true) return
            list.triedAt = now()
            val fresh = try { item.renew?.invoke() } catch (e: InterruptedException) {
                throw e
            } catch (_: Exception) {
                if (++list.failures < 3) return
                null
            }
            if (served !== item || ahead.stopped) return
            if (fresh != null && item.media.takeOver(fresh)) list.failures = 0
            else { list.reported = true; item.onTrouble(why) }
        } finally {
            list.renewing.unlock()
        }
    }

    private fun OutputStream.head(status: String, vararg lines: String) {
        write(("HTTP/1.1 $status\r\n" + lines.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n").toByteArray())
    }

    internal companion object {
        private fun Closeable.closeQuietly() { try { close() } catch (_: IOException) { } }

        private const val RETRIES = 4

        /** Connections of one television; more means that it left some behind. */
        private const val MANY = 8
        private const val STUCK_MS = 45_000L

        /** Half a minute or more of a stream at 1080p. */
        private const val AHEAD_PARTS = 24L * 1024 * 1024

        /** Less: a television often drops a file to ask for another point of it. */
        private const val AHEAD_FILE = 8L * 1024 * 1024

        /** What a DLNA player is told: whether times or bytes can be asked for (OP) and that this is a stream. */
        fun dlnaFeatures(media: TvMedia, timed: Boolean = false): String {
            val seekable = media is TvMedia.File && media.length > 0
            return "DLNA.ORG_OP=${if (timed) "10" else if (seekable) "01" else "00"};DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        }

        private fun npt(ms: Long) = "%.3f".format(java.util.Locale.ROOT, ms / 1000.0)

        /**
         * The time asked for, in seconds or H:MM:SS. Null = none, or one that makes no sense: the video is sent as if nothing
         * had been asked, because a television that gets an error there shows nothing at all. The end is not looked at.
         */
        fun parseTimeSeek(header: String?): Long? {
            val text = header?.trim()?.takeIf { it.startsWith("npt", ignoreCase = true) }?.substring(3)?.trim()?.takeIf { it.startsWith("=") } ?: return null
            if ('-' !in text) return null
            val start = text.substring(1).substringBefore('-').trim()
            val plain = start.isNotEmpty() && start.all { it.isDigit() || it == '.' || it == ':' }
            return if (!plain) null else if (':' in start) parseDlnaTime(start) else start.toDoubleOrNull()?.let { (it * 1000).toLong() }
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

        fun didl(title: String, media: TvMedia, video: String, subtitles: String?, lengthMs: Long = 0): String = buildString {
            append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:sec=\"http://www.sec.co.kr/\">")
            append("<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>${escapeXml(title)}</dc:title><upnp:class>object.item.videoItem</upnp:class>")
            val size = (media as? TvMedia.File)?.length?.takeIf { it > 0 }?.let { " size=\"$it\"" }.orEmpty()
            val length = if (lengthMs > 0) " duration=\"${dlnaTime(lengthMs)}.${"%03d".format(java.util.Locale.ROOT, lengthMs % 1000)}\"" else ""
            append("<res protocolInfo=\"http-get:*:${media.mime}:${dlnaFeatures(media, media is TvMedia.Parts && lengthMs > 0)}\"$size$length>${escapeXml(video)}</res>")
            if (subtitles != null) {
                val s = escapeXml(subtitles)
                append("<res protocolInfo=\"http-get:*:text/srt:*\">$s</res><sec:CaptionInfo sec:type=\"srt\">$s</sec:CaptionInfo><sec:CaptionInfoEx sec:type=\"srt\">$s</sec:CaptionInfoEx>")
            }
            append("</item></DIDL-Lite>")
        }
    }
}
