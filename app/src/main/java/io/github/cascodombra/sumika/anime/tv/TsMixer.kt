package io.github.cascodombra.sumika.anime.tv

import java.io.ByteArrayOutputStream
import java.io.IOException

/** The pieces do not have the form this expects. */
internal class NotMixable(why: String) : IOException(why)

/** When a piece plays. [section] changes where the clock written inside the stream starts over. */
internal class TsSpan(val startMs: Long, val endMs: Long, val section: Int)

/**
 * Puts a sound that comes in pieces of its own inside the pieces of the video, as most televisions play only one
 * stream. Nothing is encoded again: the packets of the sound take their place among those of the video, by the clock
 * both carry. Any sound already in the video is left out. One for each connection, as it remembers where it got to;
 * [read] gives a piece of the sound, and is asked only when its time comes.
 */
internal class TsMixer(private val sound: List<TsSpan>, startMs: Long, private val read: (Int) -> ByteArray) {
    /** Some sound with one time on it, already in packets. */
    private class Slice(val time: Long, val section: Int, val piece: Int, val packets: ByteArray)

    private val waiting = ArrayDeque<Slice>()
    private var next = sound.indexOfLast { it.startMs <= startMs }.coerceAtLeast(0)
    private var started = false
    private var counter = 0
    /** How the sound is announced: its type and description. Known from its first piece on. */
    private var entry: ByteArray? = null
    private var soundPid = -1
    private var pmtPid = -1
    private var videoPid = -1
    private var dropped = emptySet<Int>()

    fun mix(video: ByteArray, span: TsSpan, last: Boolean = false): ByteArray {
        if (entry == null) load()
        val out = ByteArrayOutputStream(video.size + video.size / 8)
        var at = 0
        while (at + PACKET <= video.size) {
            if (video[at] != SYNC) throw NotMixable("lost the packets of the video")
            val pid = pid(video, at)
            val first = video[at + 1].toInt() and 0x40 != 0
            when {
                pid == 0 && first -> { pmtPid = pmtPid(video, at) ?: pmtPid; out.write(video, at, PACKET) }
                pid == pmtPid && first -> out.write(announce(video, at))
                pid in dropped -> {}
                else -> {
                    if (pid == videoPid && first) time(video, at, decoding = true)?.let { insert(out, it, span) }
                    out.write(video, at, PACKET)
                }
            }
            at += PACKET
        }
        if (videoPid < 0) throw NotMixable("no video")
        // Pieces of sound already over must not pile up, whatever their clock says.
        while (waiting.isNotEmpty() && (last || sound[waiting.first().piece].endMs <= span.endMs)) emit(out)
        return out.toByteArray()
    }

    /** The sound due by [now], a little ahead as a television wants it. */
    private fun insert(out: ByteArrayOutputStream, now: Long, span: TsSpan) {
        while (true) {
            val unit = waiting.firstOrNull()
            if (unit == null) {
                val piece = sound.getOrNull(next) ?: return
                if (piece.startMs > span.endMs || piece.section > span.section) return
                load()
                continue
            }
            if (unit.section > span.section) return
            if (unit.section == span.section) {
                val ahead = distance(unit.time, now)
                if (ahead > LEAD) return
                // Starting halfway: what comes before the picture is not for anybody.
                if (!started && ahead < 0) { waiting.removeFirst(); continue }
                started = true
            }
            emit(out)
        }
    }

    private fun emit(out: ByteArrayOutputStream) {
        val packets = waiting.removeFirst().packets
        for (at in packets.indices step PACKET) {
            packets[at + 1] = (packets[at + 1].toInt() and 0xE0 or (soundPid shr 8)).toByte()
            packets[at + 2] = soundPid.toByte()
            packets[at + 3] = (packets[at + 3].toInt() and 0xF0 or counter).toByte()
            // Counted only when they carry something.
            if (packets[at + 3].toInt() and 0x10 != 0) counter = counter + 1 and 0x0F
        }
        out.write(packets)
    }

    private fun load() {
        val index = next
        val span = sound.getOrNull(index) ?: throw NotMixable("no sound")
        val bytes = read(index)
        next++
        if (isTs(bytes)) unpack(bytes, span, index) else wrap(bytes, span, index)
    }

    /** Sound in MPEG-TS: only its own packets are kept, without the clock, which is the video's. */
    private fun unpack(bytes: ByteArray, span: TsSpan, index: Int) {
        var table = -1
        var pid = -1
        var time = -1L
        var packets = ByteArrayOutputStream()
        fun close() { if (time >= 0) waiting += Slice(time, span.section, index, packets.toByteArray()); packets = ByteArrayOutputStream() }
        for (at in 0..bytes.size - PACKET step PACKET) {
            if (bytes[at] != SYNC) throw NotMixable("lost the packets of the sound")
            val here = pid(bytes, at)
            val first = bytes[at + 1].toInt() and 0x40 != 0
            if (here == 0 && first) table = pmtPid(bytes, at) ?: table
            else if (here == table && first) {
                val found = streams(bytes, at).streams.firstOrNull { it.type in SOUND } ?: throw NotMixable("no sound in its own stream")
                pid = found.pid
                if (entry == null) entry = found.bytes
            } else if (here == pid) {
                if (first) { close(); time = time(bytes, at, decoding = false) ?: throw NotMixable("sound without a time") }
                if (time < 0) continue
                val packet = bytes.copyOfRange(at, at + PACKET)
                if (packet[3].toInt() and 0x20 != 0) {
                    val length = packet[4].toInt() and 0xFF
                    if (length > 0) { packet[5] = 0; packet.fill(-1, 6, minOf(5 + length, PACKET)) }
                }
                packets.write(packet)
            }
        }
        close()
        if (pid < 0) throw NotMixable("no sound in its own stream")
    }

    /** Bare AAC, with its time in a tag in front: it is put in packets here. */
    private fun wrap(bytes: ByteArray, span: TsSpan, index: Int) {
        var at = 0
        var start = -1L
        while (at + 10 <= bytes.size && text(bytes, at, 3) == "ID3") {
            val end = at + 10 + ((bytes[at + 6].toInt() and 0x7F shl 21) or (bytes[at + 7].toInt() and 0x7F shl 14) or (bytes[at + 8].toInt() and 0x7F shl 7) or (bytes[at + 9].toInt() and 0x7F))
            val mark = (at..minOf(end, bytes.size) - OWNER.length - 8).firstOrNull { text(bytes, it, OWNER.length) == OWNER }
            if (mark != null) start = (0 until 8).fold(0L) { n, i -> n shl 8 or (bytes[mark + OWNER.length + i].toLong() and 0xFF) } and CLOCK
            at = end
        }
        if (start < 0) throw NotMixable("sound without a time")
        if (entry == null) entry = byteArrayOf(0x0F, 0, 0, 0xF0.toByte(), 0)
        var frames = 0L
        while (at + 7 <= bytes.size) {
            val from = at
            val rate = RATES.getOrNull(bytes[at + 2].toInt() shr 2 and 0x0F)
            var held = 0
            while (held < FRAMES && at + 7 <= bytes.size) {
                if (bytes[at] != 0xFF.toByte() || bytes[at + 1].toInt() and 0xF6 != 0xF0 || rate == null) throw NotMixable("not AAC")
                val size = (bytes[at + 3].toInt() and 3 shl 11) or (bytes[at + 4].toInt() and 0xFF shl 3) or (bytes[at + 5].toInt() and 0xFF shr 5)
                if (size < 7) throw NotMixable("not AAC")
                if (at + size > bytes.size) { at = bytes.size; break }
                at += size
                held++
            }
            if (held == 0) break
            val time = start + frames * 1024 * 90_000 / rate!! and CLOCK
            waiting += Slice(time, span.section, index, pack(time, bytes.copyOfRange(from, from + sizeOf(bytes, from, held))))
            frames += held
        }
    }

    private fun sizeOf(bytes: ByteArray, from: Int, frames: Int): Int {
        var at = from
        repeat(frames) { at += (bytes[at + 3].toInt() and 3 shl 11) or (bytes[at + 4].toInt() and 0xFF shl 3) or (bytes[at + 5].toInt() and 0xFF shr 5) }
        return at - from
    }

    private fun pack(time: Long, data: ByteArray): ByteArray {
        val length = data.size + 8
        val pes = byteArrayOf(
            0, 0, 1, 0xC0.toByte(), (if (length > 0xFFFF) 0 else length shr 8).toByte(), (if (length > 0xFFFF) 0 else length).toByte(), 0x80.toByte(), 0x80.toByte(), 5,
            (0x21 or (time shr 29).toInt() and 0x2F).toByte(), (time shr 22).toByte(), ((time shr 14).toInt() or 1).toByte(), (time shr 7).toByte(), ((time shl 1).toInt() or 1).toByte(),
        ) + data
        val out = ByteArrayOutputStream()
        var at = 0
        while (at < pes.size) {
            val room = minOf(PACKET - 4, pes.size - at)
            val spare = PACKET - 4 - room
            val packet = ByteArray(PACKET) { -1 }
            packet[0] = SYNC
            packet[1] = if (at == 0) 0x40 else 0
            packet[3] = if (spare > 0) 0x30 else 0x10
            if (spare > 0) packet[4] = (spare - 1).toByte()
            if (spare > 1) packet[5] = 0
            pes.copyInto(packet, PACKET - room, at, at + room)
            out.write(packet)
            at += room
        }
        return out.toByteArray()
    }

    /** The table of the video with the new sound in it, in place of any other. */
    private fun announce(video: ByteArray, at: Int): ByteArray {
        val table = streams(video, at)
        val old = table.streams.filter { it.type in SOUND }
        val kept = table.streams - old.toSet()
        videoPid = kept.firstOrNull { it.type in PICTURE }?.pid ?: throw NotMixable("no video")
        dropped = old.map { it.pid }.toSet()
        // The clock of the whole stream would go away with that sound.
        if (table.clock in dropped) throw NotMixable("the sound carries the clock")
        if (soundPid < 0) soundPid = (0x1F0..0x1FFE).first { pid -> pid != pmtPid && pid != table.clock && table.streams.none { it.pid == pid } }
        val mine = entry!!.copyOf().also { it[1] = (0xE0 or (soundPid shr 8)).toByte(); it[2] = soundPid.toByte() }
        val body = kept.fold(table.head) { all, s -> all + s.bytes } + mine
        val length = body.size - 3 + 4
        body[1] = (body[1].toInt() and 0xF0 or (length shr 8)).toByte()
        body[2] = length.toByte()
        val check = crc(body)
        val section = body + byteArrayOf((check shr 24).toByte(), (check shr 16).toByte(), (check shr 8).toByte(), check.toByte())
        if (section.size > PACKET - 5) throw NotMixable("table too long")
        return ByteArray(PACKET) { -1 }.also { p ->
            video.copyInto(p, 0, at, at + 4)
            p[3] = (p[3].toInt() and 0xDF or 0x10).toByte()
            p[4] = 0
            section.copyInto(p, 5)
        }
    }

    internal class Stream(val type: Int, val pid: Int, val bytes: ByteArray)
    internal class Table(val head: ByteArray, val clock: Int, val streams: List<Stream>)

    companion object {
        private const val PACKET = 188
        private const val SYNC: Byte = 0x47
        private const val CLOCK = (1L shl 33) - 1
        /** A fifth of a second. */
        private const val LEAD = 18_000L
        private const val FRAMES = 8
        private const val OWNER = "com.apple.streaming.transportStreamTimestamp\u0000"
        private val PICTURE = setOf(0x01, 0x02, 0x10, 0x1B, 0x24)
        private val SOUND = setOf(0x03, 0x04, 0x0F, 0x11, 0x81, 0x87)
        private val RATES = listOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350)

        private fun isTs(b: ByteArray) = b.size >= PACKET && b[0] == SYNC && (b.size < 2 * PACKET || b[PACKET] == SYNC)
        private fun text(b: ByteArray, at: Int, length: Int) = if (at + length > b.size) "" else String(b, at, length, Charsets.ISO_8859_1)
        internal fun pid(b: ByteArray, at: Int) = b[at + 1].toInt() and 0x1F shl 8 or (b[at + 2].toInt() and 0xFF)

        /** Whether this piece of video already has a sound inside. */
        fun hasSound(video: ByteArray): Boolean {
            var table = -1
            for (at in 0..video.size - PACKET step PACKET) {
                val here = pid(video, at)
                if (video[at + 1].toInt() and 0x40 == 0) continue
                if (here == 0) table = pmtPid(video, at) ?: table
                else if (here == table) return streams(video, at).streams.any { it.type in SOUND }
            }
            return false
        }

        /** How far [a] is ahead of [b], on a clock that starts over every 26 hours. */
        internal fun distance(a: Long, b: Long): Long = (a - b and CLOCK).let { if (it > CLOCK / 2) it - CLOCK - 1 else it }

        /** Where the content of a packet starts. */
        internal fun content(b: ByteArray, at: Int): Int? {
            val flags = b[at + 3].toInt()
            if (flags and 0x10 == 0) return null
            val start = at + 4 + if (flags and 0x20 != 0) 1 + (b[at + 4].toInt() and 0xFF) else 0
            return start.takeIf { it < at + PACKET }
        }

        private fun table(b: ByteArray, at: Int): ByteArray {
            val start = content(b, at)?.let { it + 1 + (b[it].toInt() and 0xFF) } ?: throw NotMixable("empty table")
            if (start + 3 > at + PACKET) throw NotMixable("table too long")
            val end = start + 3 + (b[start + 1].toInt() and 0x0F shl 8 or (b[start + 2].toInt() and 0xFF))
            // Split over more packets: it never happens with a picture and a few sounds.
            if (end > at + PACKET || end - start < 12) throw NotMixable("table too long")
            return b.copyOfRange(start, end - 4)
        }

        internal fun pmtPid(b: ByteArray, at: Int): Int? {
            val t = table(b, at)
            return (8..t.size - 4 step 4).firstOrNull { t[it].toInt() != 0 || t[it + 1].toInt() != 0 }?.let { t[it + 2].toInt() and 0x1F shl 8 or (t[it + 3].toInt() and 0xFF) }
        }

        internal fun streams(b: ByteArray, at: Int): Table {
            val t = table(b, at)
            val head = 12 + (t[10].toInt() and 0x0F shl 8 or (t[11].toInt() and 0xFF))
            val list = ArrayList<Stream>()
            var i = head
            while (i + 5 <= t.size) {
                val end = i + 5 + (t[i + 3].toInt() and 0x0F shl 8 or (t[i + 4].toInt() and 0xFF))
                if (end > t.size) throw NotMixable("broken table")
                list += Stream(t[i].toInt() and 0xFF, t[i + 1].toInt() and 0x1F shl 8 or (t[i + 2].toInt() and 0xFF), t.copyOfRange(i, end))
                i = end
            }
            if (head > t.size) throw NotMixable("broken table")
            return Table(t.copyOf(head), t[8].toInt() and 0x1F shl 8 or (t[9].toInt() and 0xFF), list)
        }

        /** The time on a picture or a sound: when it is shown, or when it must be [decoding]. */
        private fun time(b: ByteArray, at: Int, decoding: Boolean): Long? {
            val s = content(b, at) ?: return null
            if (s + 14 > at + PACKET || b[s].toInt() != 0 || b[s + 1].toInt() != 0 || b[s + 2].toInt() != 1) return null
            val has = b[s + 7].toInt() shr 6 and 3
            if (has and 2 == 0) return null
            val p = if (decoding && has == 3 && s + 19 <= at + PACKET) s + 14 else s + 9
            fun v(i: Int) = b[p + i].toLong() and 0xFF
            return (v(0) shr 1 and 7 shl 30) or (v(1) shl 22) or (v(2) shr 1 shl 15) or (v(3) shl 7) or (v(4) shr 1)
        }

        internal fun crc(b: ByteArray): Int {
            var c = -1
            for (x in b) {
                c = c xor (x.toInt() and 0xFF shl 24)
                repeat(8) { c = if (c < 0) c shl 1 xor 0x04C11DB7 else c shl 1 }
            }
            return c
        }
    }
}
