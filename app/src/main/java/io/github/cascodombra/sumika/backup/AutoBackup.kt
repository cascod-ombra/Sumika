package io.github.cascodombra.sumika.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.cascodombra.sumika.SumikaApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.concurrent.TimeUnit

/** How often an automatic backup runs; [hours] is 0 when disabled. */
enum class AutoBackupFrequency(val hours: Int) {
    OFF(0),
    EVERY_6_HOURS(6),
    DAILY(24),
    EVERY_2_DAYS(48),
    WEEKLY(168);

    /** Interval in hours for WorkManager, or null when [OFF]. */
    val intervalHours: Long? get() = hours.takeIf { it > 0 }?.toLong()

    companion object {
        fun fromHours(hours: Int): AutoBackupFrequency =
            entries.firstOrNull { it.hours == hours } ?: OFF
    }
}

/*
 * Scheduled backups written to a folder the user picks (OpenDocumentTree).
 * Files use the same gzip-JSON format as manual backups and a fixed prefix so pruning only ever
 * deletes files created by this job. Reading anime rows directly from Room keeps the anime engine asleep.
 */
object AutoBackup {
    const val WORK_NAME = "auto-backup"
    const val FILE_PREFIX = "sumika_auto_"
    const val FILE_SUFFIX = ".sumika"
    const val MIN_KEEP = 1
    const val MAX_KEEP = 10
    const val DEFAULT_KEEP = 3

    private const val PREFS = "sumika_prefs"
    private const val KEY_FOLDER = "auto_backup_folder"
    private const val KEY_HOURS = "auto_backup_hours"
    private const val KEY_KEEP = "auto_backup_keep"
    private const val KEY_LAST = "auto_backup_last"

    private val FILE_TIME_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss", Locale.US)
            .withResolverStyle(ResolverStyle.STRICT)
    private const val STAMP_LENGTH = 19

    private val lock = Mutex()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun clampKeepLast(value: Int): Int = value.coerceIn(MIN_KEEP, MAX_KEEP)

    fun formatFileName(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val stamp = Instant.ofEpochMilli(epochMs).atZone(zone).format(FILE_TIME_FORMAT)
        return "$FILE_PREFIX$stamp$FILE_SUFFIX"
    }

    /** Parses the timestamp from an automatic backup file name, or null for any other file. */
    fun parseBackupTime(name: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (!name.startsWith(FILE_PREFIX) || !name.endsWith(FILE_SUFFIX)) return null
        val middle = name.removePrefix(FILE_PREFIX).removeSuffix(FILE_SUFFIX)
        if (middle.length != STAMP_LENGTH) return null
        return runCatching {
            LocalDateTime.parse(middle, FILE_TIME_FORMAT).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }

    /**
     * Returns the entries created by automatic backups that exceed [keepLast], oldest first.
     * Any file whose name does not strictly match [FILE_PREFIX] + timestamp + [FILE_SUFFIX] is ignored.
     */
    fun <T> selectFilesToDelete(
        entries: List<T>,
        nameOf: (T) -> String,
        keepLast: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<T> {
        val keep = clampKeepLast(keepLast)
        val matched = entries.mapNotNull { entry ->
            val name = nameOf(entry)
            parseBackupTime(name, zone)?.let { time -> Triple(entry, time, name) }
        }
        if (matched.size <= keep) return emptyList()
        val sorted = matched.sortedWith(compareBy({ it.second }, { it.third }))
        return sorted.take(sorted.size - keep).map { it.first }
    }

    fun folder(c: Context): Uri? = prefs(c).getString(KEY_FOLDER, null)?.let(Uri::parse)

    fun hasFolderPermission(c: Context, uri: Uri): Boolean =
        c.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }

    fun hasValidFolder(c: Context): Boolean {
        val uri = folder(c) ?: return false
        return hasFolderPermission(c, uri)
    }

    fun folderName(c: Context): String? = folder(c)?.let { tree ->
        runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            c.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
    }

    fun frequency(c: Context): AutoBackupFrequency =
        AutoBackupFrequency.fromHours(prefs(c).getInt(KEY_HOURS, AutoBackupFrequency.OFF.hours))

    fun setFrequency(c: Context, frequency: AutoBackupFrequency) {
        prefs(c).edit().putInt(KEY_HOURS, frequency.hours).apply()
        schedule(c, replace = true)
    }

    fun keepLast(c: Context): Int = clampKeepLast(prefs(c).getInt(KEY_KEEP, DEFAULT_KEEP))

    fun setKeepLast(c: Context, count: Int) {
        prefs(c).edit().putInt(KEY_KEEP, clampKeepLast(count)).apply()
        schedule(c, replace = false)
    }

    fun lastBackup(c: Context): Long = prefs(c).getLong(KEY_LAST, 0L)

    fun setFolder(c: Context, uri: Uri?) {
        val old = folder(c)
        if (old != null && old != uri && old != FolderSync.folder(c)) {
            runCatching {
                c.contentResolver.releasePersistableUriPermission(
                    old,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        if (uri != null) {
            c.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        prefs(c).edit().putString(KEY_FOLDER, uri?.toString()).apply()
        schedule(c, replace = true)
    }

    /**
     * Schedules or cancels the unique periodic backup job.
     * Pass [replace] = true when the user changes frequency or folder; pass false on app startup
     * so an active periodic timer is not reset on every launch.
     */
    fun schedule(c: Context, replace: Boolean = true) {
        val wm = WorkManager.getInstance(c)
        val hours = frequency(c).intervalHours
        if (hours == null || !hasValidFolder(c)) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(hours, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        val policy = if (replace) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
        wm.enqueueUniquePeriodicWork(WORK_NAME, policy, request)
    }

    private data class DocEntry(val uri: Uri, val name: String)

    private fun listChildren(c: Context, tree: Uri): List<DocEntry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = ArrayList<DocEntry>()
        c.contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { cur ->
            while (cur.moveToNext()) {
                val id = cur.getString(0) ?: continue
                val name = cur.getString(1) ?: continue
                out += DocEntry(DocumentsContract.buildDocumentUriUsingTree(tree, id), name)
            }
        }
        return out
    }

    /**
     * Writes one timestamped backup file into the configured folder and prunes older automatic backups.
     * Returns false without touching anything when disabled or when folder permission is missing.
     * Runs even in incognito mode (a backup is not reading activity).
     */
    suspend fun run(c: Context, now: Long = System.currentTimeMillis()): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            if (frequency(c) == AutoBackupFrequency.OFF) return@withContext false
            val tree = folder(c) ?: return@withContext false
            if (!hasFolderPermission(c, tree)) return@withContext false

            val resolver = c.contentResolver
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val fileName = formatFileName(now)
            val target = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", fileName)
                ?: error("Cannot create backup file")

            val db = (c.applicationContext as SumikaApplication).library.db
            try {
                val out = resolver.openOutputStream(target, "wt") ?: error("Cannot open backup file")
                out.use { Backups.write(c, db, it, withSettings = true) }
            } catch (t: Throwable) {
                runCatching { DocumentsContract.deleteDocument(resolver, target) }
                throw t
            }

            prefs(c).edit().putLong(KEY_LAST, now).apply()

            runCatching {
                val files = listChildren(c, tree)
                val toDelete = selectFilesToDelete(files, { it.name }, keepLast(c))
                for (entry in toDelete) {
                    runCatching { DocumentsContract.deleteDocument(resolver, entry.uri) }
                }
            }
            true
        }
    }
}

class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        AutoBackup.run(applicationContext)
        Result.success()
    } catch (_: SecurityException) {
        Result.success()
    } catch (_: Throwable) {
        Result.retry()
    }
}
