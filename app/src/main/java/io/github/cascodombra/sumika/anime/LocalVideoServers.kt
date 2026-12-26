package io.github.cascodombra.sumika.anime

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.HttpServer
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * The small servers some extensions give their videos through ([AnimeHttpSource.createHttpServer]). The extension
 * writes a fixed address where the server will be; here it becomes a name that says which source it belongs to, and
 * that name is what the player, the downloads and the TV carry around. Only when one of them asks for it does the
 * server start, reachable from this phone alone; it stops when nobody has asked for a while.
 */
internal class LocalVideoServers(
    private val scope: CoroutineScope,
    private val idleMs: Long = 5 * 60_000L,
    private val source: (Long) -> AnimeSource?,
) {
    private class Running(val source: AnimeHttpSource, val server: HttpServer) {
        var inUse = 0
        var leaving: Job? = null
    }

    private val lock = Any()
    private val running = HashMap<Long, Running>()
    /** Replaced by those of an updated extension, but still sending something. */
    private val finishing = HashSet<Running>()
    /** Every port given out so far: playlists written by a server go on naming the one it had. */
    private val ports = ConcurrentHashMap<Int, Long>()
    private var closed = false

    /** [video] with addresses that lead to the server of source [id], if it uses it. New ones each time, like the links of a site. */
    fun address(video: Video, id: Long): Video {
        if (!video.usesHttpServer()) return video
        val host = "http://${Random.nextLong().toULong().toString(36)}.$id$SUFFIX:1"
        return video.copy(
            videoUrl = placeholder.replace(video.videoUrl, host),
            subtitleTracks = video.subtitleTracks.map { it.copy(url = placeholder.replace(it.url, host)) },
            audioTracks = video.audioTracks.map { it.copy(url = placeholder.replace(it.url, host)) },
        )
    }

    /** Makes a client able to open those addresses. */
    fun join(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val before = builder.build()
        return builder
            // First of all, so what the extension added to its client sees the address it expects and can answer itself.
            .apply { interceptors().add(0, Interceptor(::serve)) }
            // Last of all, so only what really leaves for the server takes the name that may go without https.
            .addInterceptor { chain ->
                val asked = chain.request()
                if (!ours(asked.url)) return@addInterceptor chain.proceed(asked)
                val named = asked.url.on(NAME)
                val response = chain.proceed(asked.newBuilder().url(named).build())
                val end = response.request
                // The name stays in here: who reads the answer finds the address it asked for, or the one the server sent it to.
                when {
                    end.url == named -> response.newBuilder().request(asked).build()
                    end.url.host == NAME -> response.newBuilder().request(end.newBuilder().url(end.url.on(HERE)).build()).build()
                    else -> response
                }
            }
            .dns(PhoneDns(before.dns))
            .proxySelector(PhoneProxies(before.proxySelector))
            .addNetworkInterceptor { chain ->
                val asked = chain.request()
                // A site must not send the player to something that listens on the phone.
                if (isThisPhone(asked.url) && !isThisPhone(chain.call().request().url)) throw IOException("The site leads to an address of this phone")
                if (!isThisPhone(asked.url)) return@addNetworkInterceptor chain.proceed(asked).also { sent ->
                    // Not even one that a server of ours sent it to first.
                    if (sent.header("Location")?.let(asked.url::resolve)?.let(::isThisPhone) == true) {
                        sent.close()
                        throw IOException("The site leads to an address of this phone")
                    }
                }
                if (asked.url.host != NAME) return@addNetworkInterceptor chain.proceed(asked)
                val response = chain.proceed(asked.newBuilder().header("Host", "localhost:${asked.url.port}").build())
                val next = response.header("Location")?.toHttpUrlOrNull()?.takeIf(::ours) ?: return@addNetworkInterceptor response
                response.newBuilder().header("Location", next.on(NAME).toString()).build()
            }
    }

    private fun ours(url: HttpUrl) = isThisPhone(url) && ports.containsKey(url.port)

    private fun HttpUrl.on(host: String) = newBuilder().host(host).build()

    fun close() = synchronized(lock) {
        closed = true
        running.keys.toList().forEach(::stop)
        finishing.forEach { runCatching { it.server.stop() } }
        finishing.clear()
    }

    private fun serve(chain: Interceptor.Chain): Response {
        val asked = chain.request()
        // Nobody else may say this name.
        if (asked.url.host == NAME) throw IOException("The site leads to an address of this phone")
        val id = owner(asked.url) ?: return chain.proceed(asked)
        val used = take(id)
        val done = AtomicBoolean()
        fun leave() { if (done.compareAndSet(false, true)) leave(id, used) }
        try {
            val here = asked.url.newBuilder().host(HERE).port(used.server.listeningPort).build()
            val response = chain.proceed(asked.newBuilder().url(here).build())
            val body = response.body
            val held = object : ForwardingSource(body.source()) {
                override fun close() = try { super.close() } finally { leave() }
            }
            return response.newBuilder()
                // Links inside a playlist start from its address, which must stay the lasting one. Not if the server sent elsewhere.
                .apply { if (response.request.url == here) request(asked) }
                .body(held.buffer().asResponseBody(body.contentType(), body.contentLength()))
                .build()
        } catch (e: Throwable) {
            leave()
            throw e
        }
    }

    /** The source whose server [url] leads to. */
    private fun owner(url: HttpUrl): Long? =
        if (url.port == 1 && url.host.endsWith(SUFFIX)) url.host.removeSuffix(SUFFIX).substringAfterLast('.').toLongOrNull()
        else if (isThisPhone(url)) ports[url.port]
        else null

    private fun take(id: Long): Running = synchronized(lock) {
        if (closed) throw IOException("The anime side is closed")
        val current = source(id) as? AnimeHttpSource ?: throw IOException("The extension of this video is not installed")
        val known = running[id]
        // An updated extension brings a new source: the old code answers no more, once it has finished what it was sending.
        val used = if (known != null && known.source === current && known.server.isAlive) known else {
            if (known != null && known.inUse > 0) running.remove(id)?.let(finishing::add) else stop(id)
            start(id, current)
        }
        used.leaving?.cancel()
        used.inUse++
        used
    }

    private fun leave(id: Long, used: Running) = synchronized(lock) {
        if (--used.inUse > 0) return@synchronized
        if (running[id] !== used) {
            finishing.remove(used)
            runCatching { used.server.stop() }
            return@synchronized
        }
        used.leaving = scope.launch {
            delay(idleMs)
            synchronized(lock) { if (used.inUse == 0 && running[id] === used) stop(id) }
        }
    }

    private fun start(id: Long, from: AnimeHttpSource): Running {
        val server = try {
            from.createHttpServer()?.apply {
                setServerSocketFactory(NanoHTTPD.ServerSocketFactory { PhoneOnly() })
                start()
            }
        } catch (e: Throwable) {
            throw IOException("The server of this extension did not start", e)
        }
        if (server?.isAlive != true) throw IOException("The server of this extension did not start")
        ports[server.listeningPort] = id
        return Running(from, server).also { running[id] = it }
    }

    private fun stop(id: Long) {
        val old = running.remove(id) ?: return
        old.leaving?.cancel()
        runCatching { old.server.stop() }
    }

    /** By itself the server would listen on the home network too. */
    private class PhoneOnly : ServerSocket() {
        override fun bind(endpoint: SocketAddress?, backlog: Int) =
            super.bind(InetSocketAddress(InetAddress.getByName(HERE), (endpoint as? InetSocketAddress)?.port ?: 0), backlog)
    }

    // Compared by what they wrap: clients with the same ones go on sharing their connections.
    private data class PhoneDns(val others: Dns) : Dns {
        override fun lookup(hostname: String) = if (hostname == NAME) listOf(InetAddress.getByName(HERE)) else others.lookup(hostname)
    }

    private data class PhoneProxies(val others: ProxySelector) : ProxySelector() {
        override fun select(uri: URI): List<Proxy> = if (uri.host == NAME) listOf(Proxy.NO_PROXY) else others.select(uri)
        override fun connectFailed(uri: URI, address: SocketAddress, error: IOException) = others.connectFailed(uri, address, error)
    }

    companion object {
        private const val HERE = "127.0.0.1"
        /** The only name that may go without https (res/xml/network.xml). It exists in the clients made by [join] alone. */
        private const val NAME = "phone.invalid"
        private const val SUFFIX = ".localhost"
        /** What extensions write ([HttpServer.PLACEHOLDER_URL]). */
        private val placeholder = Regex("""http://localhost:1(?!\d)""")
        private val loopback = Regex("""127\.\d+\.\d+\.\d+|::1|0\.0\.0\.0|::|(.+\.)?localhost""")

        internal fun isThisPhone(url: HttpUrl) = loopback.matches(url.host) || url.host == NAME

        /** The same for every video of a source: the first part of the name changes each time. */
        internal fun site(host: String) = if (host.endsWith("$SUFFIX:1")) host.substringAfter('.') else host
    }
}
