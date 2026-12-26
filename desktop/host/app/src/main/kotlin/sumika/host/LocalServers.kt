package sumika.host

import eu.kanade.tachiyomi.animesource.model.HttpServer
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue

/**
 * The small servers some extensions give their videos through. On a phone they listen on the phone itself; nobody
 * can reach this process, and it stays so: the app listens in their place (`local.rs`) and passes here what the
 * player asks. The server does not notice: its door and its connections are only made of memory.
 *
 *   app  -> {"id":0,"cmd":"line","line":7,"source":"12","head":"<base64>"}  someone asks for something
 *   host -> {"line":7,"data":"<base64>"} ... {"line":7,"end":true}
 *   app  -> {"id":0,"cmd":"line","line":7,"taken":65536}                    that much was passed on
 *   app  -> {"id":0,"cmd":"line","line":7,"end":true}                       who asked has left
 */
internal class LocalServers(private val say: (JsonObject) -> Unit) {
    private class Running(val source: AnimeHttpSource, val server: HttpServer, val door: Door)

    private val servers = ConcurrentHashMap<Long, Running>()
    private val turns = ConcurrentHashMap<Long, Any>()
    private val lines = ConcurrentHashMap<Long, Line>()

    /** Starts the server of a source, as if it listened at [port], where the app does. */
    fun start(source: AnimeHttpSource, port: Int) = synchronized(turns.computeIfAbsent(source.id) { Any() }) {
        servers[source.id]?.let { if (it.source === source && it.door.port == port && it.server.isAlive) return@synchronized }
        stop(source.id)
        val server = checkNotNull(source.createHttpServer()) { "This extension did not start the server of its videos." }
        val door = Door(port)
        server.setServerSocketFactory(NanoHTTPD.ServerSocketFactory { door })
        server.start()
        check(server.isAlive) { "The server of this extension did not start." }
        servers[source.id] = Running(source, server, door)
    }

    /** Waits for one that is starting: it would stay, with the code of an extension that has left. */
    fun stop(source: Long) = synchronized(turns.computeIfAbsent(source) { Any() }) {
        servers.remove(source)?.let { r -> runCatching { r.server.stop() }; r.door.close() }
        Unit
    }

    /** What the app says about a connection. Never waits: other answers come after it. */
    fun event(r: JsonObject) {
        val number = r["line"]!!.jsonPrimitive.long
        fun text(k: String) = r[k]?.jsonPrimitive?.contentOrNull
        val head = text("head")
        when {
            head != null -> {
                val line = Line(number, Base64.getDecoder().decode(head))
                val door = text("source")?.toLongOrNull()?.let { servers[it] }?.door
                if (door == null || lines.size >= MOST) return line.over()
                lines[number] = line
                if (!door.offer(line)) line.close()
            }
            text("end") != null -> lines[number]?.close()
            else -> lines[number]?.taken(r["taken"]?.jsonPrimitive?.int ?: 0)
        }
    }

    /** What the server believes to be its open port. */
    private class Door(val port: Int) : ServerSocket() {
        private val waiting = LinkedBlockingQueue<Any>()
        @Volatile private var shut = false

        /** False if it closed meanwhile: nobody will ever come for that one. */
        fun offer(line: Socket): Boolean {
            waiting.offer(line)
            return !shut
        }

        override fun accept(): Socket {
            val next = if (shut) null else waiting.take() as? Socket
            return next ?: throw SocketException("closed")
        }

        override fun close() {
            shut = true
            // Whoever is waiting at the door is woken; whoever was waiting outside is sent away.
            waiting.filterIsInstance<Socket>().forEach { it.close() }
            waiting.offer(Unit)
        }

        override fun isClosed() = shut
        override fun isBound() = true
        override fun bind(endpoint: SocketAddress?) = Unit
        override fun bind(endpoint: SocketAddress?, backlog: Int) = Unit
        override fun getLocalPort() = port
        override fun getInetAddress(): InetAddress = InetAddress.getLoopbackAddress()
        override fun setReuseAddress(on: Boolean) = Unit
        override fun setSoTimeout(timeout: Int) = Unit
    }

    /** One connection: the request is already whole, the answer goes to the app a little at a time. */
    private inner class Line(private val number: Long, head: ByteArray) : Socket() {
        private val lock = Object()
        private val request = ByteArrayInputStream(head)
        private var onTheWay = 0
        private var shut = false

        private val answer = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                var at = off
                while (at < off + len) {
                    val n = minOf(PIECE, off + len - at)
                    synchronized(lock) {
                        // The player reads only what it needs: until it does, the site waits too.
                        while (!shut && onTheWay >= WINDOW) lock.wait()
                        if (shut) throw SocketException("closed")
                        onTheWay += n
                        val piece = Base64.getEncoder().encodeToString(b.copyOfRange(at, at + n))
                        say(buildJsonObject { put("line", number); put("data", piece) })
                    }
                    at += n
                }
            }

            override fun close() = this@Line.close()
        }

        fun taken(n: Int) = synchronized(lock) {
            onTheWay -= n
            lock.notifyAll()
        }

        fun over() = say(buildJsonObject { put("line", number); put("end", true) })

        override fun close() {
            synchronized(lock) {
                if (shut) return
                shut = true
                lock.notifyAll()
            }
            lines.remove(number, this)
            over()
        }

        override fun isClosed() = synchronized(lock) { shut }
        override fun isConnected() = true
        override fun getInputStream(): InputStream = request
        override fun getOutputStream(): OutputStream = answer
        override fun getInetAddress(): InetAddress = InetAddress.getLoopbackAddress()
        override fun setSoTimeout(timeout: Int) = Unit
        override fun setTcpNoDelay(on: Boolean) = Unit
        override fun shutdownInput() = Unit
        override fun shutdownOutput() = Unit
    }

    private companion object {
        const val PIECE = 48 * 1024
        /** How much may be on its way to the app for each connection. The app counts too (`local.rs`). */
        const val WINDOW = 512 * 1024
        const val MOST = 64
    }
}
