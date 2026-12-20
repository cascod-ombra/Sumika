package io.github.cascodombra.sumika.extension.repo

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalSerializationApi::class)
class StoreProtoTest {
    private val key = "a".repeat(64)

    @Test
    fun mangaLayoutSourcesInField8() {
        val index = StoreIndex(
            "Repo", "R", key, StoreIndex.Contact("https://x"), null,
            StoreIndex.ExtensionList(listOf(entry())),
        )
        val back = StoreProto.index(ProtoBuf.encodeToByteArray(index))
        assertEquals(index, back)
    }

    @Test
    fun animeLayoutTorrentFlagInField8SourcesInField9() {
        val e = Proto().apply {
            str(1, "Anime"); str(2, "pkg.anime"); msg(3, Proto().apply { str(1, "https://a/apk"); str(2, "https://a/icon") })
            str(4, "16"); varint(5, 12); str(6, "16.12"); varint(7, 1); varint(8, 1)
            msg(9, Proto().apply { varint(1, 42); str(2, "Src"); str(3, "it"); str(4, "https://s") })
            varint(77, 5) // unknown field: skipped
        }
        val bytes = Proto().apply {
            str(1, "Anime repo"); str(3, key); msg(101, Proto().apply { msg(1, e) })
        }.bytes()
        val i = StoreProto.index(bytes)
        val got = i.extensionList!!.extensions.single()
        assertEquals("pkg.anime", got.packageName)
        assertEquals(12L, got.versionCode)
        assertEquals(StoreIndex.Warning.SAFE, got.contentWarning)
        assertEquals(listOf(StoreIndex.Source(42, "Src", "it", "https://s")), got.sources)
        assertEquals("https://a/apk", got.resources.apkUrl)
    }

    @Test(expected = IllegalArgumentException::class)
    fun truncatedInputFailsLoudly() {
        val good = ProtoBuf.encodeToByteArray(StoreIndex("Repo", "", key, extensionList = StoreIndex.ExtensionList(listOf(entry()))))
        StoreProto.index(good.copyOf(good.size - 5))
    }

    private fun entry() = StoreIndex.Entry(
        "Ext", "pkg.ext", StoreIndex.Resources("https://a/apk", "https://a/icon"), "1.5", 3, "1.5.3",
        StoreIndex.Warning.NSFW, listOf(StoreIndex.Source(7, "Src", "en", "")),
    )

    /** Tiny protobuf writer for test input. */
    private class Proto {
        private val out = ByteArrayOutputStream()
        private fun raw(v: Long) { var x = v; while (true) { if (x and 0x7f.inv().toLong() == 0L) { out.write(x.toInt()); return }; out.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 } }
        fun varint(f: Int, v: Long) { raw((f shl 3).toLong()); raw(v) }
        fun bytes(f: Int, b: ByteArray) { raw(((f shl 3) or 2).toLong()); raw(b.size.toLong()); out.write(b) }
        fun str(f: Int, s: String) = bytes(f, s.encodeToByteArray())
        fun msg(f: Int, p: Proto) = bytes(f, p.bytes())
        fun bytes(): ByteArray = out.toByteArray()
    }
}
