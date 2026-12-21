package io.github.cascodombra.sumika.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.cascodombra.sumika.SumikaApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/*
 * Sync without a server: every install that points at the same folder (a Syncthing folder, a USB drive,
 * a cloud folder the phone mirrors) reads the shared file, merges it into its library with the backup
 * rules, then writes the merged result back. Settings stay per device.
 */
object FolderSync {
    const val FILE = "sumika-sync.sumika"
    private const val PREFS = "sumika_prefs"
    private val lock = Mutex()

    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun folder(c: Context): Uri? = p(c).getString("sync_folder", null)?.let(Uri::parse)
    fun lastSync(c: Context): Long = p(c).getLong("sync_last", 0L)

    fun setFolder(c: Context, uri: Uri?) {
        val old = folder(c)
        if (old != null && old != uri) runCatching {
            c.contentResolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        if (uri != null) {
            c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        p(c).edit().putString("sync_folder", uri?.toString()).remove("sync_last").apply()
    }

    /** Folder name to show in Settings. */
    fun folderName(c: Context): String? = folder(c)?.let { tree ->
        runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            c.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
    }

    private fun findFile(c: Context, tree: Uri): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        c.contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { cur ->
            while (cur.moveToNext()) {
                if (cur.getString(1) == FILE) return DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0))
            }
        }
        return null
    }

    data class Result(val merged: Int, val written: Int)

    /** Reads the shared file (if any), merges it, writes the merged library back. Null when no folder is set. */
    suspend fun run(c: Context): Result? = lock.withLock {
        withContext(Dispatchers.IO) {
            if (io.github.cascodombra.sumika.AppPrefs.incognito(c)) return@withContext null
            val tree = folder(c) ?: return@withContext null
            val db = (c.applicationContext as SumikaApplication).library.db
            var merged = 0
            val existing = findFile(c, tree)
            if (existing != null) {
                val (b, other) = c.contentResolver.openInputStream(existing)!!.use { Backups.read(it) }
                merged = Backups.restore(c, db, b.copy(settings = emptyMap()), other).let { it.manga + it.anime }
            }
            val target = existing ?: DocumentsContract.createDocument(
                c.contentResolver,
                DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
                "application/octet-stream", FILE,
            ) ?: error("Cannot create the sync file")
            val written = c.contentResolver.openOutputStream(target, "wt")!!.use { out ->
                Backups.write(c, db, out, withSettings = false)
            }
            p(c).edit().putLong("sync_last", System.currentTimeMillis()).apply()
            Result(merged, written.manga.size + written.anime.size)
        }
    }

    /** Runs a sync in the background (app opened or left); a sync already waiting is replaced. */
    fun schedule(c: Context) {
        if (io.github.cascodombra.sumika.AppPrefs.incognito(c) || folder(c) == null) return
        WorkManager.getInstance(c).enqueueUniqueWork("folder-sync", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<SyncWorker>().build())
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val error = runCatching { FolderSync.run(applicationContext) }.exceptionOrNull() ?: return Result.success()
        // A broken or oversized shared file stays broken: retrying would only waste battery.
        val hopeless = error is BackupTooLargeException ||
            error is kotlinx.serialization.SerializationException ||
            error is IllegalArgumentException
        return if (hopeless) Result.failure() else Result.retry()
    }
}
