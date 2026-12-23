package io.github.cascodombra.sumika.reader

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.Locale

/** What an image file really is: sources often give pages no extension, or the wrong one. */
enum class ImageType(val extension: String, val mime: String) {
    JPEG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    WEBP("webp", "image/webp"),
    GIF("gif", "image/gif"),
    AVIF("avif", "image/avif"),
    ;

    companion object {
        fun of(head: ByteArray): ImageType {
            fun at(from: Int, text: String) = head.size >= from + text.length && text.indices.all { head[from + it] == text[it].code.toByte() }
            return when {
                at(1, "PNG") -> PNG
                at(0, "GIF8") -> GIF
                at(0, "RIFF") && at(8, "WEBP") -> WEBP
                at(4, "ftypavi") -> AVIF
                else -> JPEG
            }
        }

        fun of(file: File): ImageType = file.inputStream().use { input ->
            val head = ByteArray(16)
            of(head.copyOf(input.read(head).coerceAtLeast(0)))
        }
    }
}

/** Takes one page out of the reader, as the source gave it: into the gallery, or to another app. */
object PageExport {
    /** The shared copies, each in its own folder. */
    private fun sharedDir(context: Context) = File(context.cacheDir, "shared")

    /** Drops copies older than a day. The newer ones stay: the app that got one may open it much later, even after Sumika was closed. */
    fun forgetOldCopies(context: Context, now: Long = System.currentTimeMillis()) {
        sharedDir(context).listFiles()?.forEach { if (now - it.lastModified() > KEEP_MS) it.deleteRecursively() }
    }

    private const val KEEP_MS = 24 * 60 * 60 * 1000L

    /** A file name can take 255 bytes, and a Japanese character alone takes three. */
    private const val PART_BYTES = 110

    /** "Series - Chapter 12 - 005.jpg", without what a file name cannot hold. */
    fun fileName(series: String, chapter: String, page: Int, type: ImageType): String =
        listOf(clean(series), clean(chapter), String.format(Locale.ROOT, "%03d", page + 1))
            .filter { it.isNotEmpty() }.joinToString(" - ") + "." + type.extension

    private fun clean(name: String): String {
        val safe = name.map { if (it.isISOControl() || it in "\\/:*?\"<>|") ' ' else it }.joinToString("")
        val whole = safe.replace(Regex("\\s+"), " ").trim()
        // Whole characters only: some are made of two.
        val short = StringBuilder()
        var bytes = 0
        for (point in whole.codePoints()) {
            val character = String(Character.toChars(point))
            bytes += character.toByteArray().size
            if (bytes > PART_BYTES) break
            short.append(character)
        }
        return short.toString().trim(' ', '.')
    }

    /** The intent that hands a copy of [page] to the app the user picks. */
    fun share(context: Context, page: File, name: String, mime: String): Intent {
        forgetOldCopies(context)
        val dir = File(sharedDir(context), System.currentTimeMillis().toString())
        dir.mkdirs()
        val copy = page.copyTo(File(dir, name), overwrite = true)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Also what lets the system sheet show the picture.
        send.clipData = ClipData.newRawUri(null, uri)
        return Intent.createChooser(send, null)
    }

    /** Into Pictures/Sumika, which needs no permission. */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun saveToGallery(context: Context, page: File, name: String, mime: String) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Sumika")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("The gallery did not take the picture")
        try {
            write(context, page, uri)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /** Into the file the user has just made. If it fails, nothing broken is left there. */
    fun saveTo(context: Context, page: File, to: Uri) {
        try {
            write(context, page, to)
        } catch (e: Throwable) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, to) }
            throw e
        }
    }

    private fun write(context: Context, page: File, to: Uri) {
        val out = context.contentResolver.openOutputStream(to) ?: throw IOException("The file cannot be written")
        out.use { o -> page.inputStream().use { it.copyTo(o) } }
    }
}
