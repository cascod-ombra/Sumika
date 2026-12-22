package io.github.cascodombra.sumika.local

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.github.cascodombra.sumika.reader.PageStreamSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Built-in source for files on the device. The user picks one folder (Storage Access Framework,
 * no storage permission); inside it every subfolder is a series and every child of a series is a
 * chapter: a CBZ/ZIP archive or a folder of images. An image named cover/folder/poster is the
 * series cover, otherwise the first page of the first chapter is used.
 */
class LocalSource(private val context: Context) : CatalogueSource, PageStreamSource {

    override val id: Long = ID
    override val name: String = "Local files"

    @Deprecated("Use the language API instead", ReplaceWith("language"))
    override val lang: String = "other"
    override val supportsLatest: Boolean = false

    private val resolver: ContentResolver get() = context.contentResolver
    private val prefs get() = context.getSharedPreferences("sumika_prefs", Context.MODE_PRIVATE)

    /** The folder the user picked, or null. */
    val folder: Uri? get() = prefs.getString(KEY_FOLDER, null)?.let(Uri::parse)

    fun setFolder(uri: Uri) {
        folder?.takeIf { it != uri }?.let { old ->
            runCatching { resolver.releasePersistableUriPermission(old, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        resolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit().putString(KEY_FOLDER, uri.toString()).apply()
    }

    /** Readable name of the picked folder, for the UI. */
    fun folderName(): String? = folder?.let { tree ->
        runCatching { document(tree, DocumentsContract.getTreeDocumentId(tree))?.name }.getOrNull()
    }

    override suspend fun getPopularManga(page: Int): MangasPage = getSearchManga(page, "", FilterList())

    override suspend fun getLatestUpdates(page: Int): MangasPage = getPopularManga(page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = withContext(Dispatchers.IO) {
        val tree = folder ?: error("Choose a folder for local files first")
        val series = children(tree, DocumentsContract.getTreeDocumentId(tree))
            .filter { it.isDir && !it.name.startsWith(".") }
            .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
            .sortedWith(compareBy(LocalNames.natural) { it.name })
        MangasPage(series.map { toManga(tree, it) }, hasNextPage = false)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = withContext(Dispatchers.IO) {
        val tree = folder ?: error("Choose a folder for local files first")
        val dir = document(tree, manga.url) ?: error("This folder is no longer on the device")
        val details = if (fetchDetails) toManga(tree, dir) else manga
        // Like online sources, newest first (the library keeps that order as source_order).
        val list = if (fetchChapters) chapterDocs(tree, dir.id).asReversed().map { doc ->
            SChapter.create().apply {
                url = (if (doc.isDir) "dir:" else "zip:") + doc.id
                name = LocalNames.chapterName(doc.name)
                chapter_number = LocalNames.chapterNumber(doc.name)
                date_upload = doc.modified
            }
        } else chapters
        SMangaUpdate(details, list)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = getPageList(chapter, null)

    internal suspend fun getPageList(chapter: SChapter, session: File?): List<Page> = withContext(Dispatchers.IO) {
        val tree = folder ?: error("Choose a folder for local files first")
        val kind = chapter.url.substringBefore(':')
        val docId = chapter.url.substringAfter(':')
        val names = when (kind) {
            "dir" -> children(tree, docId).filter { !it.isDir && LocalNames.isImage(it.name) }
                .sortedWith(compareBy(LocalNames.natural) { it.name }).map { it.id }
            else -> zipImages(archive(tree, docId, session))
        }
        if (names.isEmpty()) error("No images in this chapter")
        names.map { n -> Page(url = "${chapter.url}\n$n", imageUrl = "${chapter.url}\n$n") }
    }

    /** The bytes of one page, for the reader. */
    override fun openPage(page: Page): InputStream = openPage(page, null)

    internal fun openPage(page: Page, session: File?): InputStream {
        val tree = folder ?: error("Choose a folder for local files first")
        val chapterUrl = page.url.substringBefore('\n')
        val entry = page.url.substringAfter('\n')
        return if (chapterUrl.startsWith("dir:")) {
            resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, entry)) ?: error("Cannot open the page")
        } else {
            val zip = ZipFile(archive(tree, chapterUrl.substringAfter(':'), session))
            val e = zip.getEntry(entry) ?: run { zip.close(); error("Page not found in the archive") }
            object : java.io.FilterInputStream(zip.getInputStream(e)) {
                override fun close() { super.close(); zip.close() }
            }
        }
    }

    // ---- covers ----

    private fun toManga(tree: Uri, dir: Doc): SManga = SManga.create().apply {
        url = dir.id
        title = dir.name
        initialized = true
        thumbnail_url = cover(tree, dir)
        status = SManga.UNKNOWN
    }

    private fun cover(tree: Uri, dir: Doc): String? {
        val kids = children(tree, dir.id)
        kids.firstOrNull { !it.isDir && LocalNames.isCover(it.name) }?.let {
            return DocumentsContract.buildDocumentUriUsingTree(tree, it.id).toString()
        }
        val file = File(context.filesDir, "local-covers/${hash(dir.id)}.img")
        if (file.length() > 0) return Uri.fromFile(file).toString()
        val first = chapterDocs(tree, dir.id, kids).firstOrNull() ?: return null
        return runCatching {
            file.parentFile?.mkdirs()
            val input: InputStream = if (first.isDir) {
                val img = children(tree, first.id).filter { !it.isDir && LocalNames.isImage(it.name) }
                    .minWithOrNull(compareBy(LocalNames.natural) { it.name }) ?: return null
                resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, img.id)) ?: return null
            } else {
                val zipFile = archive(tree, first.id)
                val entry = zipImages(zipFile).firstOrNull() ?: return null
                val zip = ZipFile(zipFile)
                object : java.io.FilterInputStream(zip.getInputStream(zip.getEntry(entry))) {
                    override fun close() { super.close(); zip.close() }
                }
            }
            input.use { i -> file.outputStream().use { i.copyTo(it) } }
            Uri.fromFile(file).toString()
        }.getOrNull()
    }

    // ---- documents ----

    private data class Doc(val id: String, val name: String, val isDir: Boolean, val modified: Long, val size: Long)

    private fun chapterDocs(tree: Uri, seriesId: String, kids: List<Doc> = children(tree, seriesId)): List<Doc> =
        kids.filter { (it.isDir && !it.name.startsWith(".")) || (!it.isDir && LocalNames.isArchive(it.name)) }
            .sortedWith(compareBy(LocalNames.natural) { it.name })

    private fun children(tree: Uri, parentId: String): List<Doc> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        return query(uri)
    }

    private fun document(tree: Uri, id: String): Doc? =
        query(DocumentsContract.buildDocumentUriUsingTree(tree, id)).firstOrNull()

    private fun query(uri: Uri): List<Doc> {
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val out = mutableListOf<Doc>()
        val rows = try {
            resolver.query(uri, cols, null, null, null)
        } catch (e: SecurityException) {
            // The grant is gone (app reinstalled, folder removed). The cause is left out: screens show the
            // deepest message, and the one of the system is a stack trace.
            throw java.io.IOException("Sumika can no longer open the folder of your local files. Choose it again in Settings › Data and storage.")
        }
        rows?.use { c ->
            while (c.moveToNext()) {
                out += Doc(
                    id = c.getString(0),
                    name = c.getString(1) ?: continue,
                    isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                    modified = if (c.isNull(3)) 0 else c.getLong(3),
                    size = if (c.isNull(4)) 0 else c.getLong(4),
                )
            }
        }
        return out
    }

    /**
     * A local copy of an archive, for random access to its pages. Kept in the cache keyed by the
     * document and its last change, so it is copied again only when the file changes.
     */
    private fun archive(tree: Uri, docId: String, session: File? = null): File {
        val doc = document(tree, docId) ?: error("This file is no longer on the device")
        val dir = (session?.resolve("archives") ?: File(context.cacheDir, "local-archives")).apply { mkdirs() }
        val file = File(dir, "${hash(docId)}-${doc.modified}-${doc.size}.zip")
        if (file.length() > 0) return file
        dir.listFiles()?.filter { it.name.startsWith(hash(docId)) }?.forEach { it.delete() }
        // Keep the cache small: at most the 5 archives used last.
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach { it.delete() }
        val tmp = File(dir, file.name + ".part")
        resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, docId))?.use { i ->
            tmp.outputStream().use { i.copyTo(it) }
        } ?: error("Cannot open the archive")
        tmp.renameTo(file)
        return file
    }

    private fun zipImages(file: File): List<String> = ZipFile(file).use { zip ->
        zip.entries().asSequence()
            .filter { !it.isDirectory && LocalNames.isImage(it.name.substringAfterLast('/')) && !it.name.startsWith("__MACOSX") }
            .map { it.name }
            .sortedWith(LocalNames.natural)
            .toList()
    }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    companion object {
        const val ID = 0L
        private const val KEY_FOLDER = "local_folder"
    }
}
