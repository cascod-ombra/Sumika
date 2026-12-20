package io.github.cascodombra.sumika.extension.repo

/**
 * Reads index.pb by hand instead of with a fixed schema, because repositories disagree on one
 * field: manga repositories put the sources in field 8, anime repositories use field 8 for a
 * "torrent" flag and put the sources in field 9. Unknown fields are skipped, so later additions
 * do not break the list.
 */
internal object StoreProto {

    fun index(bytes: ByteArray): StoreIndex {
        var name = ""
        var badge = ""
        var key = ""
        var contact: StoreIndex.Contact? = null
        var icon: String? = null
        var list: StoreIndex.ExtensionList? = null
        var listUrl: String? = null
        Reader(bytes).forEach { f, r ->
            when (f) {
                1 -> name = r.string()
                2 -> badge = r.string()
                3 -> key = r.string()
                4 -> contact = contact(r.bytes())
                5 -> icon = r.string()
                101 -> list = list(r.bytes())
                102 -> listUrl = r.string()
                else -> r.skip()
            }
        }
        return StoreIndex(name, badge, key, contact, icon, list, listUrl)
    }

    fun list(bytes: ByteArray): StoreIndex.ExtensionList {
        val entries = mutableListOf<StoreIndex.Entry>()
        Reader(bytes).forEach { f, r -> if (f == 1) entries += entry(r.bytes()) else r.skip() }
        return StoreIndex.ExtensionList(entries)
    }

    private fun contact(bytes: ByteArray): StoreIndex.Contact {
        var website = ""
        var discord: String? = null
        Reader(bytes).forEach { f, r ->
            when (f) {
                1 -> website = r.string()
                2 -> discord = r.string()
                else -> r.skip()
            }
        }
        return StoreIndex.Contact(website, discord)
    }

    private fun entry(bytes: ByteArray): StoreIndex.Entry {
        var name = ""
        var pkg = ""
        var resources = StoreIndex.Resources("")
        var lib = ""
        var code = 0L
        var version = ""
        var warning = StoreIndex.Warning.UNSPECIFIED
        val sources = mutableListOf<StoreIndex.Source>()
        Reader(bytes).forEach { f, r ->
            when {
                f == 1 -> name = r.string()
                f == 2 -> pkg = r.string()
                f == 3 -> resources = resources(r.bytes())
                f == 4 -> lib = r.string()
                f == 5 -> code = r.varint()
                f == 6 -> version = r.string()
                f == 7 -> warning = StoreIndex.Warning.entries.getOrElse(r.varint().toInt()) { StoreIndex.Warning.UNSPECIFIED }
                (f == 8 || f == 9) && r.wire == 2 -> sources += source(r.bytes())
                else -> r.skip()
            }
        }
        return StoreIndex.Entry(name, pkg, resources, lib, code, version, warning, sources)
    }

    private fun resources(bytes: ByteArray): StoreIndex.Resources {
        var apk = ""
        var icon = ""
        Reader(bytes).forEach { f, r ->
            when (f) {
                1 -> apk = r.string()
                2 -> icon = r.string()
                else -> r.skip()
            }
        }
        return StoreIndex.Resources(apk, icon)
    }

    private fun source(bytes: ByteArray): StoreIndex.Source {
        var id = 0L
        var name = ""
        var lang = ""
        var home = ""
        Reader(bytes).forEach { f, r ->
            when (f) {
                1 -> id = r.varint()
                2 -> name = r.string()
                3 -> lang = r.string()
                4 -> home = r.string()
                else -> r.skip()
            }
        }
        return StoreIndex.Source(id, name, lang, home)
    }

    /** Minimal protobuf reader: varints, length-delimited fields and skipping of everything else. */
    private class Reader(private val b: ByteArray) {
        private var i = 0
        var wire = 0
            private set

        fun forEach(block: (field: Int, reader: Reader) -> Unit) {
            while (i < b.size) {
                val tag = varint()
                wire = (tag and 7).toInt()
                val field = (tag ushr 3).toInt()
                require(field > 0) { "invalid protobuf field" }
                block(field, this)
            }
        }

        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(i < b.size && shift < 64) { "truncated protobuf" }
                val c = b[i++].toInt()
                result = result or ((c and 0x7f).toLong() shl shift)
                if (c and 0x80 == 0) return result
                shift += 7
            }
        }

        fun bytes(): ByteArray {
            require(wire == 2) { "expected a length-delimited field" }
            val len = varint().toInt()
            require(len >= 0 && i + len <= b.size) { "truncated protobuf" }
            return b.copyOfRange(i, i + len).also { i += len }
        }

        fun string(): String = bytes().decodeToString()

        fun skip() {
            when (wire) {
                0 -> varint()
                1 -> i += 8
                2 -> bytes()
                5 -> i += 4
                else -> error("unsupported protobuf wire type $wire")
            }
            require(i <= b.size) { "truncated protobuf" }
        }
    }
}
