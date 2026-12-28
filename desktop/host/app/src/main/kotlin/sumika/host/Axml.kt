package sumika.host

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What the host needs from an extension's binary AndroidManifest.xml. */
data class Manifest(
    val pkg: String,
    val versionName: String,
    val versionCode: Long,
    val features: List<String>,
    val meta: Map<String, Any>,
)

/** Minimal reader for Android's binary XML (AXML): string pool + start elements. */
object Axml {
    fun parse(bytes: ByteArray): Manifest {
        // Keiyoushi's desktop JARs carry a plain-text manifest instead of binary XML.
        if (bytes.size > 5 && String(bytes, 0, 5, Charsets.UTF_8).trimStart('\uFEFF').startsWith("<")) return parseText(bytes)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.getShort(0).toInt() == 0x0003) { "not a binary XML manifest" }
        var strings: List<String> = emptyList()
        var pkg = ""
        var versionName = ""
        var versionCode = 0L
        val features = mutableListOf<String>()
        val meta = LinkedHashMap<String, Any>()
        var pos = b.getShort(2).toInt() and 0xffff
        while (pos + 8 <= bytes.size) {
            val type = b.getShort(pos).toInt() and 0xffff
            val headerSize = b.getShort(pos + 2).toInt() and 0xffff
            val size = b.getInt(pos + 4)
            if (size <= 0) break
            when (type) {
                0x0001 -> strings = readPool(b, pos)
                0x0102 -> {
                    val name = strings.getOrNull(b.getInt(pos + 20)) ?: ""
                    val attrStart = b.getShort(pos + 24).toInt() and 0xffff
                    val attrSize = b.getShort(pos + 26).toInt() and 0xffff
                    val count = b.getShort(pos + 28).toInt() and 0xffff
                    val attrs = HashMap<String, Any?>()
                    for (i in 0 until count) {
                        val a = pos + 16 + attrStart + i * attrSize
                        val attrName = strings.getOrNull(b.getInt(a + 4)) ?: continue
                        val raw = b.getInt(a + 8)
                        val dataType = b.get(a + 15).toInt() and 0xff
                        val data = b.getInt(a + 16)
                        attrs[attrName] = when (dataType) {
                            0x03 -> strings.getOrNull(data)
                            0x10, 0x11 -> data
                            0x12 -> data != 0
                            0x04 -> Float.fromBits(data)
                            else -> if (raw >= 0) strings.getOrNull(raw) else data
                        }
                    }
                    when (name) {
                        "manifest" -> {
                            pkg = attrs["package"] as? String ?: ""
                            versionName = attrs["versionName"]?.toString() ?: ""
                            versionCode = (attrs["versionCode"] as? Number)?.toLong() ?: 0L
                        }
                        "uses-feature" -> (attrs["name"] as? String)?.let { features += it }
                        "meta-data" -> {
                            val key = attrs["name"] as? String
                            val value = attrs["value"]
                            if (key != null && value != null) meta[key] = value
                        }
                    }
                }
            }
            pos += if (type == 0x0003) headerSize else size
        }
        return Manifest(pkg, versionName, versionCode, features, meta)
    }

    private fun parseText(bytes: ByteArray): Manifest {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // No DTDs or external entities: this file comes from a third party.
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(bytes.inputStream())
        val ns = "http://schemas.android.com/apk/res/android"
        val root = doc.documentElement
        fun android(e: org.w3c.dom.Element, name: String) = e.getAttributeNS(ns, name).ifEmpty { e.getAttribute("android:$name") }
        val features = (0 until doc.getElementsByTagName("uses-feature").length)
            .map { android(doc.getElementsByTagName("uses-feature").item(it) as org.w3c.dom.Element, "name") }
        val meta = LinkedHashMap<String, Any>()
        val nodes = doc.getElementsByTagName("meta-data")
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as org.w3c.dom.Element
            meta[android(e, "name")] = android(e, "value")
        }
        return Manifest(
            pkg = root.getAttribute("package"),
            versionName = android(root, "versionName"),
            versionCode = android(root, "versionCode").toLongOrNull() ?: 0L,
            features = features,
            meta = meta,
        )
    }

    private fun readPool(b: ByteBuffer, start: Int): List<String> {
        val headerSize = b.getShort(start + 2).toInt() and 0xffff
        val count = b.getInt(start + 8)
        val flags = b.getInt(start + 16)
        val stringsStart = b.getInt(start + 20)
        val utf8 = flags and 0x100 != 0
        return List(count) { i ->
            val off = start + stringsStart + b.getInt(start + headerSize + i * 4)
            if (utf8) {
                var p = off
                p += if (b.get(p).toInt() and 0x80 != 0) 2 else 1 // utf-16 length
                var len = b.get(p).toInt() and 0xff
                if (len and 0x80 != 0) { len = ((len and 0x7f) shl 8) or (b.get(p + 1).toInt() and 0xff); p += 2 } else p += 1
                String(ByteArray(len) { b.get(p + it) }, Charsets.UTF_8)
            } else {
                var p = off
                var len = b.getShort(p).toInt() and 0xffff
                if (len and 0x8000 != 0) { len = ((len and 0x7fff) shl 16) or (b.getShort(p + 2).toInt() and 0xffff); p += 4 } else p += 2
                String(CharArray(len) { b.getChar(p + it * 2) })
            }
        }
    }
}
