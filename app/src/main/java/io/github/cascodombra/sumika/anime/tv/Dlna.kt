package io.github.cascodombra.sumika.anime.tv

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** A television (or any DLNA player) found on the home network. */
data class TvDevice(val id: String, val name: String, val maker: String, val address: InetAddress, val avTransport: URI, val rendering: URI?) {
    val samsung: Boolean get() = maker.contains("samsung", ignoreCase = true)
}

/** Opens sockets on the home network, going around a VPN when the phone allows it. */
interface HomeNetwork {
    /** This phone's address there, which the television connects to. */
    val address: InetAddress
    fun bind(socket: Socket)
    fun bind(socket: DatagramSocket)
}

/** The television refused a command; [code] is the UPnP error, or the HTTP status. */
internal class TvRefused(val action: String, val code: Int) : IOException("$action refused ($code)")

/** Looks for players with SSDP. Answers come one by one, for a few seconds. */
internal class TvFinder(private val network: HomeNetwork, private val target: InetSocketAddress = InetSocketAddress("239.255.255.250", 1900)) {
    fun search(millis: Int = 4_000, found: (TvDevice) -> Unit) {
        val seen = HashSet<String>()
        DatagramSocket(null).use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(network.address, 0))
            network.bind(socket)
            val ask = searchMessage().toByteArray()
            val end = System.nanoTime() + millis * 1_000_000L
            var nextAsk = 0L
            val buffer = ByteArray(4096)
            while (System.nanoTime() < end && !Thread.currentThread().isInterrupted) {
                // Multicast gets lost easily: the question is repeated.
                if (System.nanoTime() >= nextAsk) {
                    socket.send(DatagramPacket(ask, ask.size, target))
                    nextAsk = System.nanoTime() + 1_200_000_000L
                }
                socket.soTimeout = 300
                val packet = DatagramPacket(buffer, buffer.size)
                try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                val location = locationOf(String(packet.data, 0, packet.length)) ?: continue
                // A device speaks only for itself: an answer that points elsewhere is not followed.
                if (location.host != packet.address.hostAddress || !seen.add(location.toString())) continue
                val device = runCatching { describe(TvHttp(network).get(location), location, packet.address) }.getOrNull() ?: continue
                if (seen.add(device.id)) found(device)
            }
        }
    }

    internal companion object {
        fun searchMessage() = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: $AV_TRANSPORT\r\n\r\n"

        fun locationOf(answer: String): URI? = answer.lineSequence()
            .firstOrNull { it.startsWith("location:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
            ?.let { runCatching { URI(it) }.getOrNull() }
            ?.takeIf { it.scheme == "http" && it.host != null }

        fun describe(xml: String, location: URI, address: InetAddress): TvDevice? {
            val root = parseXml(xml)
            val services = root.all("service").associate { it.text("serviceType") to it.text("controlURL") }
            val base = root.text("URLBase").takeIf { it.isNotBlank() }?.let { runCatching { URI(it) }.getOrNull() }?.takeIf { it.host == location.host } ?: location
            fun control(type: String) = services.entries.firstOrNull { it.key.startsWith(type) }?.value?.takeIf { it.isNotBlank() }
                ?.let { runCatching { base.resolve(it) }.getOrNull() }?.takeIf { it.host == location.host }
            val transport = control("urn:schemas-upnp-org:service:AVTransport:") ?: return null
            return TvDevice(
                root.text("UDN").ifBlank { location.toString() }, root.text("friendlyName").ifBlank { address.hostAddress.orEmpty() },
                root.text("manufacturer"), address, transport, control("urn:schemas-upnp-org:service:RenderingControl:"),
            )
        }
    }
}

internal const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
internal const val RENDERING = "urn:schemas-upnp-org:service:RenderingControl:1"

/** Where the television is in the video. */
data class TvPosition(val positionMs: Long, val durationMs: Long, val uri: String)

/** The commands of one television. Every call blocks and may throw [IOException]. */
internal class TvRemote(val device: TvDevice, @Volatile var network: HomeNetwork) {
    @Volatile private var active: TvHttp? = null

    fun interrupt() { active?.interrupt() }

    // These two wait: the television may be asking its owner whether to allow this phone.
    fun load(uri: String, metadata: String) { call("SetAVTransportURI", "CurrentURI" to uri, "CurrentURIMetaData" to metadata, patience = 30_000) }
    fun play(patience: Int = 30_000) { call("Play", "Speed" to "1", patience = patience) }
    fun pause() { call("Pause") }
    fun stop() { call("Stop") }
    fun seek(ms: Long) { call("Seek", "Unit" to "REL_TIME", "Target" to dlnaTime(ms)) }
    fun state(patience: Int = 5_000): String = call("GetTransportInfo", patience = patience).text("CurrentTransportState")
    fun position(patience: Int = 5_000): TvPosition = call("GetPositionInfo", patience = patience).let {
        TvPosition(parseDlnaTime(it.text("RelTime")) ?: 0, parseDlnaTime(it.text("TrackDuration")) ?: 0, it.text("TrackURI"))
    }
    fun volume(): Int? = device.rendering?.let { call("GetVolume", "Channel" to "Master", to = it, service = RENDERING).text("CurrentVolume").toIntOrNull() }
    fun volume(value: Int) { device.rendering?.let { call("SetVolume", "Channel" to "Master", "DesiredVolume" to value.toString(), to = it, service = RENDERING) } }

    private fun call(action: String, vararg args: Pair<String, String>, to: URI = device.avTransport, service: String = AV_TRANSPORT, patience: Int = 5_000): Element {
        val body = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
            append("<u:$action xmlns:u=\"$service\"><InstanceID>0</InstanceID>")
            args.forEach { (k, v) -> append("<$k>${escapeXml(v)}</$k>") }
            append("</u:$action></s:Body></s:Envelope>")
        }
        val http = TvHttp(network)
        active = http
        val (status, answer) = try {
            http.request("POST", to, mapOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to "\"$service#$action\""), body.toByteArray(), patience)
        } finally { active = null }
        if (status !in 200..299) throw TvRefused(action, runCatching { parseXml(answer).text("errorCode").toInt() }.getOrDefault(status))
        return parseXml(answer)
    }
}

/**
 * The few HTTP requests a television needs, straight on a socket: the app forbids clear-text HTTP everywhere,
 * and that stays true, but no television on a home network speaks anything else.
 */
internal class TvHttp(private val network: HomeNetwork) {
    @Volatile private var active: Socket? = null

    fun interrupt() { try { active?.close() } catch (_: IOException) { } }

    fun get(uri: URI): String = request("GET", uri).let { (status, body) -> if (status == 200) body else throw IOException("HTTP $status") }

    fun request(method: String, uri: URI, headers: Map<String, String> = emptyMap(), body: ByteArray = ByteArray(0), patience: Int = 5_000): Pair<Int, String> {
        val port = if (uri.port > 0) uri.port else 80
        Socket().use { socket ->
            active = socket
            network.bind(socket)
            socket.soTimeout = patience
            socket.connect(InetSocketAddress(InetAddress.getByName(uri.host), port), minOf(patience, 3_000))
            val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val head = buildString {
                append("$method $path HTTP/1.1\r\nHost: ${uri.host}:$port\r\nConnection: close\r\nContent-Length: ${body.size}\r\n")
                headers.forEach { (k, v) -> append("$k: $v\r\n") }
                append("\r\n")
            }
            socket.getOutputStream().apply { write(head.toByteArray() + body); flush() }
            return readAnswer(BufferedInputStream(socket.getInputStream()))
        }
    }

    internal companion object {
        private const val MAX_BYTES = 512 * 1024

        fun readAnswer(input: InputStream): Pair<Int, String> {
            var status: Int
            var headers: Map<String, String>
            do {
                status = readLine(input).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Not HTTP")
                headers = readHeaders(input)
            } while (status == 100)
            val out = ByteArrayOutputStream()
            if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
                while (true) {
                    val size = readLine(input).substringBefore(';').trim().toIntOrNull(16) ?: throw IOException("Bad chunk")
                    if (size == 0) break
                    copy(input, out, size)
                    readLine(input)
                }
            } else {
                copy(input, out, headers["content-length"]?.toIntOrNull())
            }
            return status to out.toString("UTF-8")
        }

        /** Headers by lower-case name, up to the empty line. */
        fun readHeaders(input: InputStream): Map<String, String> = buildMap {
            while (true) {
                val line = readLine(input)
                if (line.isEmpty()) break
                if (size > 100) throw IOException("Too many headers")
                put(line.substringBefore(':').trim().lowercase(), line.substringAfter(':', "").trim())
            }
        }

        fun readLine(input: InputStream): String {
            val line = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) { if (line.isEmpty()) throw IOException("Closed") else break }
                if (c == '\n'.code) break
                if (c != '\r'.code) line.append(c.toChar())
                if (line.length > 8_192) throw IOException("Line too long")
            }
            return line.toString()
        }

        private fun copy(input: InputStream, out: ByteArrayOutputStream, length: Int?) {
            val buffer = ByteArray(8_192)
            var left = length ?: Int.MAX_VALUE
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size, left))
                if (n < 0) { if (length == null) return else throw IOException("Cut short") }
                if (out.size() + n > MAX_BYTES) throw IOException("Too long")
                out.write(buffer, 0, n)
                left -= n
            }
        }
    }
}

/** H:MM:SS, the only form every television accepts. */
internal fun dlnaTime(ms: Long): String = (ms.coerceAtLeast(0) / 1000).let { "%d:%02d:%02d".format(java.util.Locale.ROOT, it / 3600, it / 60 % 60, it % 60) }

/** Null for "NOT_IMPLEMENTED" and the like. */
internal fun parseDlnaTime(text: String): Long? {
    val parts = text.trim().split(':')
    if (parts.size != 3) return null
    val h = parts[0].toLongOrNull() ?: return null
    val m = parts[1].toLongOrNull() ?: return null
    val s = parts[2].toDoubleOrNull() ?: return null
    return if (h < 0 || m < 0 || s < 0) null else (h * 3600 + m * 60) * 1000 + (s * 1000).toLong()
}

internal fun escapeXml(text: String): String = buildString {
    text.forEach { c ->
        when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            c == '\'' -> append("&apos;")
            c < ' ' && c != '\n' && c != '\t' && c != '\r' -> {}
            else -> append(c)
        }
    }
}

internal fun parseXml(xml: String): Element {
    // It comes from the network: no document types, so no external entities and no entity bombs.
    if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) throw IOException("Unexpected XML")
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    return try {
        factory.newDocumentBuilder().apply { setErrorHandler(null) }.parse(xml.trim().trim('\u0000').byteInputStream()).documentElement
    } catch (e: org.xml.sax.SAXException) {
        throw IOException(e)
    }
}

internal fun Element.all(name: String): List<Element> = getElementsByTagNameNS("*", name).let { list -> (0 until list.length).map { list.item(it) as Element } }
internal fun Element.text(name: String): String = all(name).firstOrNull()?.textContent?.trim().orEmpty()
