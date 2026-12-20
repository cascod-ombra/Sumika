package io.github.cascodombra.sumika.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.EpisodeUpdateRow
import io.github.cascodombra.sumika.data.MangaEntity
import io.github.cascodombra.sumika.data.SeriesStat
import io.github.cascodombra.sumika.data.UpdateRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

const val NOTE_MAX_LENGTH = 2000
const val CUSTOM_COVER_MAX_SIDE_PX = 1200
const val CUSTOM_COVER_JPEG_QUALITY = 90
const val COVERS_DIR_NAME = "covers"

/** Picks the cover to display: a non-blank custom cover wins over the source thumbnail URL. */
fun effectiveCover(customCover: String?, thumbnailUrl: String?): String? =
    customCover?.takeIf { it.isNotBlank() } ?: thumbnailUrl?.takeIf { it.isNotBlank() }

/** Picks the cover to display, falling back to [thumbnailUrl] if a local custom cover file is missing. */
fun effectiveCover(
    customCover: String?,
    thumbnailUrl: String?,
    localFileExists: (String) -> Boolean,
): String? {
    val custom = customCover?.takeIf { it.isNotBlank() }
    if (custom != null && (!isLocalCoverPath(custom) || localFileExists(custom))) return custom
    return thumbnailUrl?.takeIf { it.isNotBlank() }
}

/** True when [cover] points to a local file path rather than a remote URL. */
fun isLocalCoverPath(cover: String?): Boolean {
    if (cover.isNullOrBlank()) return false
    if (cover.startsWith("/") || cover.startsWith("file://")) return true
    return cover.length >= 3 && cover[0].isLetter() && cover[1] == ':' && (cover[2] == '\\' || cover[2] == '/')
}

/** Converts a local path or `file://` URI string into a [File]. */
fun localCoverFile(path: String): File = File(path.removePrefix("file://"))

/** Runtime helper that verifies a local custom cover still exists before preferring it. */
fun resolveEffectiveCover(customCover: String?, thumbnailUrl: String?): String? =
    effectiveCover(customCover, thumbnailUrl) { path -> localCoverFile(path).isFile }

fun effectiveCover(manga: MangaEntity): String? = resolveEffectiveCover(manga.customCover, manga.thumbnailUrl)
fun effectiveCover(anime: AnimeEntity): String? = resolveEffectiveCover(anime.customCover, anime.thumbnailUrl)
fun effectiveCover(row: UpdateRow): String? = resolveEffectiveCover(row.mangaCustomCover, row.mangaCover)
fun effectiveCover(row: EpisodeUpdateRow): String? = resolveEffectiveCover(row.animeCustomCover, row.animeCover)
fun effectiveCover(stat: SeriesStat): String? = resolveEffectiveCover(stat.customCover, stat.thumbnailUrl)

/** File name for a stored custom cover: `manga-<id>.jpg` or `anime-<id>.jpg`. */
fun customCoverFileName(isAnime: Boolean, id: Long): String =
    "${if (isAnime) "anime" else "manga"}-$id.jpg"

/** Target file under `filesDir/covers/`. */
fun customCoverFile(filesDir: File, isAnime: Boolean, id: Long): File =
    File(File(filesDir, COVERS_DIR_NAME), customCoverFileName(isAnime, id))

/** Cache key combining absolute path and modification time so updates never show stale images. */
fun localCoverCacheKey(path: String, lastModifiedMs: Long): String = "$path#$lastModifiedMs"

/** Modification timestamp for a local cover path (0 for remote URLs or missing files). */
fun localCoverStamp(cover: String?): Long =
    if (isLocalCoverPath(cover)) localCoverFile(cover!!).lastModified() else 0L

/** Clamps note input to [NOTE_MAX_LENGTH] characters. */
fun clampNoteInput(text: String): String =
    if (text.length <= NOTE_MAX_LENGTH) text else text.substring(0, NOTE_MAX_LENGTH)

/** Normalizes a note for storage: enforces [NOTE_MAX_LENGTH] and turns blank text into null. */
fun normalizeNote(text: String?): String? =
    text?.take(NOTE_MAX_LENGTH)?.ifBlank { null }

/** Computes dimensions scaled so the longest side is at most [maxSide] without upscaling. */
fun computeScaledSize(width: Int, height: Int, maxSide: Int = CUSTOM_COVER_MAX_SIDE_PX): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxSide <= 0) return width to height
    val longest = maxOf(width, height)
    if (longest <= maxSide) return width to height
    val scale = maxSide.toDouble() / longest.toDouble()
    val w = (width * scale).roundToInt().coerceAtLeast(1)
    val h = (height * scale).roundToInt().coerceAtLeast(1)
    return w to h
}

/**
 * Copies the image at [uri] into `filesDir/covers/<kind>-<id>.jpg`, downscaled so the long side is
 * at most [CUSTOM_COVER_MAX_SIDE_PX] px and encoded as JPEG at ~[CUSTOM_COVER_JPEG_QUALITY] quality.
 * Evicts any previous cache entry and ensures the new file's timestamp strictly advances.
 */
suspend fun saveCustomCover(
    context: Context,
    uri: Uri,
    isAnime: Boolean,
    id: Long,
): String = withContext(Dispatchers.IO) {
    val dir = File(context.filesDir, COVERS_DIR_NAME).apply { mkdirs() }
    val dest = File(dir, customCoverFileName(isAnime, id))
    val temp = File(dir, "${dest.name}.tmp")
    val prevModified = if (dest.exists()) dest.lastModified() else 0L
    val resolver = context.contentResolver

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val boundsStream = resolver.openInputStream(uri) ?: error("Unable to open selected image")
    boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Selected file is not a valid image" }

    var sample = 1
    while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > CUSTOM_COVER_MAX_SIDE_PX * 2) {
        sample *= 2
    }
    var bitmap = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: error("Unable to decode selected image")

    try {
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        exifMatrix(orientation)?.let { matrix ->
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) {
                bitmap.recycle()
                bitmap = rotated
            }
        }

        val (targetW, targetH) = computeScaledSize(bitmap.width, bitmap.height, CUSTOM_COVER_MAX_SIDE_PX)
        if (targetW != bitmap.width || targetH != bitmap.height) {
            val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            if (scaled !== bitmap) {
                bitmap.recycle()
                bitmap = scaled
            }
        }

        temp.outputStream().use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, CUSTOM_COVER_JPEG_QUALITY, out)) {
                "Failed to save cover image"
            }
        }
        if (dest.exists()) dest.delete()
        if (!temp.renameTo(dest)) {
            temp.copyTo(dest, overwrite = true)
            temp.delete()
        }
        // Some filesystems have 1-second mtime resolution: bump if unchanged so the cache key changes.
        if (prevModified > 0L && dest.lastModified() <= prevModified) {
            dest.setLastModified(prevModified + 1000L)
        }
        evictCoverCache(context, dest.absolutePath, prevModified)
        dest.absolutePath
    } catch (t: Throwable) {
        temp.delete()
        throw t
    } finally {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}

/** Deletes the stored custom cover file (both default slot and [storedPath] if inside `filesDir/covers`). */
fun deleteCustomCoverFile(filesDir: File, isAnime: Boolean, id: Long, storedPath: String? = null) {
    val defaultFile = customCoverFile(filesDir, isAnime, id)
    runCatching { if (defaultFile.exists()) defaultFile.delete() }
    if (!storedPath.isNullOrBlank()) {
        val f = localCoverFile(storedPath)
        val coversDir = File(filesDir, COVERS_DIR_NAME).canonicalFile
        runCatching {
            if (f.canonicalFile.parentFile == coversDir && f.exists()) f.delete()
        }
    }
}

/** Removes the cached image for a local custom cover from Coil's memory and disk caches. */
fun evictCoverCache(context: Context, path: String, lastModifiedMs: Long) {
    if (lastModifiedMs <= 0L) return
    val key = localCoverCacheKey(path, lastModifiedMs)
    val loader = SingletonImageLoader.get(context)
    loader.memoryCache?.remove(MemoryCache.Key(key))
    loader.diskCache?.remove(key)
}

private fun exifMatrix(orientation: Int): Matrix? = when (orientation) {
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { setScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { setRotate(180f) }
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { setScale(1f, -1f) }
    ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply { setRotate(90f); postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { setRotate(90f) }
    ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply { setRotate(-90f); postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { setRotate(-90f) }
    else -> null
}
