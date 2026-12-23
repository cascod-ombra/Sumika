package io.github.cascodombra.sumika.anime.tv

import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/** How a picture of another shape sits on a television: whole, or cut to fill it. */
enum class TvShape { FIT, FILL }

/**
 * Changes the shape of a picture without encoding it again: H.264 says in front of the pictures which part of them is to
 * be shown, and only that is written anew. One for each connection, as packets are added and the
 * following ones must count them.
 */
internal class TsShape(private val shape: TvShape) {
    private var table = -1
    private var video = -1
    private var added = 0

    fun apply(piece: ByteArray): ByteArray {
        if (shape == TvShape.FIT) return piece
        val out = piece.copyOf()
        /** Packets to put after the one at that place. */
        val extra = HashMap<Int, ByteArray>()
        var unit = ArrayList<Int>()
        // Some packets of the picture only carry its clock: they count too for where the added ones go.
        var last = 0
        fun close() { if (unit.isNotEmpty()) rewrite(piece, out, unit)?.let { extra[last] = it }; unit = ArrayList() }
        for (at in 0..piece.size - PACKET step PACKET) {
            val pid = TsMixer.pid(piece, at)
            val first = piece[at + 1].toInt() and 0x40 != 0
            // A table this cannot read must not stop a stream that plays without.
            if (pid == 0 && first) table = runCatching { TsMixer.pmtPid(piece, at) }.getOrNull() ?: table
            else if (pid == table && first) video = runCatching { TsMixer.streams(piece, at).streams.firstOrNull { it.type == H264 }?.pid ?: -1 }.getOrDefault(video)
            else if (pid == video) {
                if (first) close()
                last = at
                val counter = piece[at + 3].toInt() + added and 0x0F
                out[at + 3] = (piece[at + 3].toInt() and 0xF0 or counter).toByte()
                if (TsMixer.content(piece, at) != null && (first || unit.isNotEmpty())) unit += at
            }
        }
        close()
        if (extra.isEmpty()) return out
        val all = ByteArrayOutputStream(out.size + extra.size * PACKET)
        var from = 0
        for (at in extra.keys.sorted()) {
            all.write(out, from, at + PACKET - from)
            all.write(extra.getValue(at))
            from = at + PACKET
        }
        all.write(out, from, out.size - from)
        return all.toByteArray()
    }

    /** Writes one picture anew inside its own packets; returns those needed for what no longer fits. */
    private fun rewrite(piece: ByteArray, out: ByteArray, unit: List<Int>): ByteArray? {
        val old = gather(piece, unit)
        var new = reshape(old) ?: return null
        val more = new.size - old.size
        val length = (new[4].toInt() and 0xFF shl 8) or (new[5].toInt() and 0xFF)
        // The length of a picture is mostly left out, and may always be.
        if (length != 0) { val l = if (length + more > 0xFFFF) 0 else length + more; new[4] = (l shr 8).toByte(); new[5] = l.toByte() }
        var done = 0
        for (at in unit) {
            val start = TsMixer.content(piece, at)!!
            new.copyInto(out, start, done, done + at + PACKET - start)
            done += at + PACKET - start
        }
        if (done == new.size) return null
        new = new.copyOfRange(done, new.size)
        val packets = ByteArrayOutputStream()
        // Those after the picture have not been counted yet, whatever else came before them.
        var counter = out[unit.last() + 3].toInt() and 0x0F
        for (from in new.indices step PACKET - 4) {
            val room = minOf(PACKET - 4, new.size - from)
            val spare = PACKET - 4 - room
            counter = counter + 1 and 0x0F
            added = added + 1 and 0x0F
            val packet = ByteArray(PACKET) { -1 }
            packet[0] = 0x47
            packet[1] = (video shr 8).toByte()
            packet[2] = video.toByte()
            packet[3] = ((if (spare > 0) 0x30 else 0x10) or counter).toByte()
            if (spare > 0) packet[4] = (spare - 1).toByte()
            if (spare > 1) packet[5] = 0
            new.copyInto(packet, PACKET - room, from, from + room)
            packets.write(packet)
        }
        return packets.toByteArray()
    }

    companion object {
        private const val PACKET = 188
        private const val H264 = 0x1B
        private const val WIDE = 16.0 / 9
        /** Less than this off 16:9 is not worth a change: it would not be seen. */
        private const val NEAR = 0.015

        private fun gather(piece: ByteArray, unit: List<Int>): ByteArray {
            val all = ByteArrayOutputStream(unit.size * PACKET)
            for (at in unit) TsMixer.content(piece, at)!!.let { all.write(piece, it, at + PACKET - it) }
            return all.toByteArray()
        }

        /** How wide the picture is for its height, or null if this cannot change it. */
        fun aspect(piece: ByteArray): Double? {
            var table = -1
            var video = -1
            val unit = ArrayList<Int>()
            for (at in 0..piece.size - PACKET step PACKET) {
                val pid = TsMixer.pid(piece, at)
                val first = piece[at + 1].toInt() and 0x40 != 0
                if (pid == 0 && first) table = TsMixer.pmtPid(piece, at) ?: table
                else if (pid == table && first) video = TsMixer.streams(piece, at).streams.firstOrNull { it.type == H264 }?.pid ?: return null
                else if (pid == video) {
                    if (first && unit.isNotEmpty()) break
                    if (TsMixer.content(piece, at) != null) unit += at
                }
            }
            val bytes = gather(piece, unit)
            val at = descriptions(bytes).firstOrNull() ?: return null
            return runCatching { Sps(unescape(bytes, at.first, at.last + 1)).aspect }.getOrNull()
        }

        fun fills(aspect: Double) = abs(aspect / WIDE - 1) < NEAR

        /** Where the descriptions of the picture (SPS) are, without what separates them. */
        private fun descriptions(b: ByteArray): List<IntRange> {
            val found = ArrayList<IntRange>()
            var i = 0
            while (i + 3 < b.size) {
                if (b[i + 2] > 1 || b[i + 2] < 0) { i += 3; continue }
                if (b[i].toInt() != 0 || b[i + 1].toInt() != 0 || b[i + 2].toInt() != 1) { i++; continue }
                val start = i + 3
                i = start
                if (b[start].toInt() and 0x1F != 7) continue
                var end = start
                while (end < b.size && !(end + 2 < b.size && b[end].toInt() == 0 && b[end + 1].toInt() == 0 && b[end + 2] in 0..1)) end++
                while (end > start && b[end - 1].toInt() == 0) end--
                found += start until end
                i = end
            }
            return found
        }

        /** The picture with its descriptions changed, never shorter; null if there is nothing to change. */
        internal fun reshape(b: ByteArray): ByteArray? {
            val out = ByteArrayOutputStream(b.size + 32)
            var from = 0
            for (at in descriptions(b)) {
                val new = runCatching { Sps(unescape(b, at.first, at.last + 1)).filled() }.getOrNull()?.let(::escape) ?: continue
                out.write(b, from, at.first - from)
                out.write(new)
                // Zeros are allowed there, and packets that keep their size need no other care.
                repeat(at.last + 1 - at.first - new.size) { out.write(0) }
                from = at.last + 1
            }
            if (from == 0) return null
            out.write(b, from, b.size - from)
            return out.toByteArray()
        }

        private fun unescape(b: ByteArray, from: Int, to: Int): ByteArray {
            val out = ByteArrayOutputStream()
            var zeros = 0
            for (i in from until to) {
                if (zeros >= 2 && b[i].toInt() == 3) { zeros = 0; continue }
                zeros = if (b[i].toInt() == 0) zeros + 1 else 0
                out.write(b[i].toInt())
            }
            return out.toByteArray()
        }

        private fun escape(b: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            var zeros = 0
            for (x in b) {
                if (zeros >= 2 && x in 0..3) { out.write(3); zeros = 0 }
                zeros = if (x.toInt() == 0) zeros + 1 else 0
                out.write(x.toInt())
            }
            return out.toByteArray()
        }

        /** Width to height of a dot, as numbered by the standard. */
        private val DOTS = listOf(
            1 to 1, 1 to 1, 12 to 11, 10 to 11, 16 to 11, 40 to 33, 24 to 11, 20 to 11, 32 to 11,
            80 to 33, 18 to 11, 15 to 11, 64 to 33, 160 to 99, 4 to 3, 3 to 2, 2 to 1,
        )
    }

    private class Bits(private val b: ByteArray) {
        var at = 0
        fun bit(): Int = (b[at shr 3].toInt() shr (7 - (at and 7)) and 1).also { at++ }
        fun bits(n: Int): Int = (0 until n).fold(0) { v, _ -> v shl 1 or bit() }
        fun ue(): Int {
            var zeros = 0
            while (bit() == 0) if (++zeros > 31) throw IllegalArgumentException("not a number")
            return (1 shl zeros) - 1 + bits(zeros)
        }
        fun se(): Int = ue().let { if (it and 1 == 1) (it + 1) / 2 else -it / 2 }
        /** One past the last bit that says something: then comes a 1 and zeros. */
        val end: Int get() = b.indexOfLast { it.toInt() != 0 }.let { it * 8 + 7 - b[it].countTrailingZeroBits() }
    }

    private class Writer {
        private val list = ArrayList<Boolean>()
        fun bits(v: Int, n: Int) { for (i in n - 1 downTo 0) list += v shr i and 1 == 1 }
        fun ue(v: Int) { val n = 32 - (v + 1).countLeadingZeroBits(); bits(0, n - 1); bits(v + 1, n) }
        fun copy(b: ByteArray, from: Int, to: Int) { val r = Bits(b).also { it.at = from }; while (r.at < to) list += r.bit() == 1 }
        fun close(): ByteArray {
            list += true
            return ByteArray((list.size + 7) / 8) { i -> (0..7).fold(0) { v, k -> v shl 1 or if (list.getOrElse(i * 8 + k) { false }) 1 else 0 }.toByte() }
        }
    }

    /** What H.264 says of its pictures: read up to what matters here, the rest is copied. */
    private class Sps(private val b: ByteArray) {
        private val cropAt: Int
        private val restAt: Int
        private val width: Int
        private val height: Int
        private val stepX: Int
        private val stepY: Int
        private val crop: List<Int>
        private val dot: Pair<Int, Int>

        init {
            val r = Bits(b)
            r.at = 8
            val profile = r.bits(8)
            r.bits(16)
            r.ue()
            var chroma = 1
            var separate = 0
            if (profile in listOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
                chroma = r.ue()
                if (chroma == 3) separate = r.bit()
                r.ue(); r.ue(); r.bit()
                if (r.bit() == 1) repeat(if (chroma == 3) 12 else 8) { list ->
                    if (r.bit() == 1) {
                        var last = 8
                        var next = 8
                        repeat(if (list < 6) 16 else 64) {
                            if (next != 0) next = last + r.se() + 256 and 0xFF
                            if (next != 0) last = next
                        }
                    }
                }
            }
            r.ue()
            when (r.ue()) {
                0 -> r.ue()
                1 -> { r.bit(); r.se(); r.se(); repeat(r.ue()) { r.se() } }
            }
            r.ue(); r.bit()
            width = (r.ue() + 1) * 16
            val rows = r.ue() + 1
            val whole = r.bit()
            height = rows * 16 * (2 - whole)
            if (whole == 0) r.bit()
            r.bit()
            stepX = if (separate == 0 && chroma in 1..2) 2 else 1
            stepY = (if (separate == 0 && chroma == 1) 2 else 1) * (2 - whole)
            cropAt = r.at
            crop = if (r.bit() == 1) listOf(r.ue() * stepX, r.ue() * stepX, r.ue() * stepY, r.ue() * stepY) else listOf(0, 0, 0, 0)
            restAt = r.at
            dot = if (r.bit() == 0 || r.bit() == 0) 1 to 1 else {
                val n = r.bits(8)
                val d = if (n == 255) r.bits(16) to r.bits(16) else DOTS.getOrElse(n) { 1 to 1 }
                if (d.first == 0 || d.second == 0) 1 to 1 else d
            }
            require(shownWidth > 0 && shownHeight > 0)
        }

        private val shownWidth get() = width - crop[0] - crop[1]
        private val shownHeight get() = height - crop[2] - crop[3]
        val aspect get() = shownWidth.toDouble() * dot.first / (shownHeight.toDouble() * dot.second)

        /** The same, showing only the middle that is as wide as a television; null if it already is. */
        fun filled(): ByteArray? {
            if (fills(aspect)) return null
            val cut = crop.toMutableList()
            val wide = aspect > WIDE
            val step = if (wide) stepX else stepY
            val away = if (wide) shownWidth * (1 - WIDE / aspect) else shownHeight * (1 - aspect / WIDE)
            val half = (away / 2 / step).roundToInt() * step
            val i = if (wide) 0 else 2
            cut[i] += half
            cut[i + 1] += half
            val w = Writer()
            w.copy(b, 0, cropAt)
            w.bits(1, 1)
            w.ue(cut[0] / stepX); w.ue(cut[1] / stepX); w.ue(cut[2] / stepY); w.ue(cut[3] / stepY)
            w.copy(b, restAt, Bits(b).end)
            return w.close()
        }
    }
}
