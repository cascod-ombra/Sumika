package io.github.cascodombra.sumika.download

import eu.kanade.tachiyomi.network.SiteCheckException
import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

internal const val MAX_PAGES_PER_CHAPTER = 4
internal const val MAX_GLOBAL_PAGE_DOWNLOADS = 8
internal const val URL_PREFETCH_BUFFER = 8
internal const val STREAM_BUFFER_BYTES = 64 * 1024

internal const val MAX_PAGE_ATTEMPTS = 4
internal const val BASE_RETRY_DELAY_MS = 1_000L
internal const val MAX_RETRY_DELAY_MS = 30_000L
internal const val MAX_RETRY_AFTER_MS = 60_000L
internal const val RETRY_JITTER_FACTOR = 0.25

internal const val CHAPTER_RETRY_DELAY_MS = 2_000L

/** Thrown when a downloaded payload is empty, an HTML/JSON error page, or otherwise unreadable as an image. */
internal class InvalidImageException(val shortReason: String) : IOException(shortReason)

/** Error carrying a short, user-facing English message and optional failing page index. */
internal class ChapterDownloadException(
    message: String,
    val pageIndex: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

internal enum class ImageFormat(val requiresStrictBounds: Boolean) {
    JPEG(requiresStrictBounds = true),
    PNG(requiresStrictBounds = true),
    GIF(requiresStrictBounds = true),
    WEBP(requiresStrictBounds = true),
    /** AVIF/HEIF may report -1 bounds on Android API < 31 where platform decoders are absent. */
    AVIF(requiresStrictBounds = false),
    HEIF(requiresStrictBounds = false),
}

internal sealed interface ImageValidationResult {
    data object Valid : ImageValidationResult
    data class Invalid(val reason: String) : ImageValidationResult
}

internal data class ResumePlan(
    val validIndices: List<Int>,
    val missingIndices: List<Int>,
)

internal data class ChapterDownloadStats(
    val totalPages: Int,
    val fetchedPages: Int,
    val reusedPages: Int,
    val bytesDownloaded: Long,
)

/**
 * Parses an HTTP `Retry-After` header (either delay-seconds or RFC 1123 HTTP-date) into
 * milliseconds relative to [nowMs]. Returns `null` when missing or malformed.
 */
internal fun parseRetryAfterMs(header: String?, nowMs: Long = System.currentTimeMillis()): Long? {
    val trimmed = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val seconds = trimmed.toLongOrNull()
    if (seconds != null) {
        if (seconds < 0L) return null
        return if (seconds > Long.MAX_VALUE / 1000L) MAX_RETRY_AFTER_MS else seconds * 1000L
    }
    return try {
        val targetMs = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant()
            .toEpochMilli()
        (targetMs - nowMs).coerceAtLeast(0L)
    } catch (_: Exception) {
        null
    }
}

/** Finds the first [HttpException] in the cause chain of [error], if any. */
internal fun findHttpException(error: Throwable): HttpException? {
    var current: Throwable? = error
    val seen = HashSet<Throwable>()
    while (current != null && seen.add(current)) {
        if (current is HttpException) return current
        current = current.cause
    }
    return null
}

/** Finds the first throwable matching [predicate] in the cause chain of [error]. */
private inline fun findInChain(error: Throwable, predicate: (Throwable) -> Boolean): Throwable? {
    var current: Throwable? = error
    val seen = HashSet<Throwable>()
    while (current != null && seen.add(current)) {
        if (predicate(current)) return current
        current = current.cause
    }
    return null
}

/** HTTP status codes that commonly indicate an expired or signed image URL worth refreshing once. */
internal fun isExpiredUrlCode(code: Int): Boolean = code == 403 || code == 404 || code == 410

/** Whether a failed page fetch or URL lookup should be retried with backoff. */
internal fun isRetryablePageError(error: Throwable): Boolean {
    // Asking again does not help with a site check either: that one is for the user.
    if (findInChain(error) { it is CancellationException || it is InterruptedException || it is SiteCheckException } != null) {
        return false
    }
    val http = findHttpException(error)
    if (http != null) {
        return http.code == 408 || http.code == 429 || http.code in 500..599
    }
    return findInChain(error) { it is IOException } != null
}

/**
 * Computes the retry delay in milliseconds before the next attempt after zero-based [attempt].
 * Honours [retryAfterHeader] when present and valid (capped at [MAX_RETRY_AFTER_MS]); otherwise uses
 * exponential backoff starting at [BASE_RETRY_DELAY_MS] with symmetric jitter.
 */
internal fun computeRetryDelayMs(
    attempt: Int,
    retryAfterHeader: String? = null,
    nowMs: Long = System.currentTimeMillis(),
    jitterRandom: Double = Random.nextDouble(),
    baseDelayMs: Long = BASE_RETRY_DELAY_MS,
    maxDelayMs: Long = MAX_RETRY_DELAY_MS,
    maxRetryAfterMs: Long = MAX_RETRY_AFTER_MS,
): Long {
    val parsedRetryAfter = parseRetryAfterMs(retryAfterHeader, nowMs)
    if (parsedRetryAfter != null) {
        return parsedRetryAfter.coerceIn(0L, maxRetryAfterMs)
    }
    val shift = attempt.coerceIn(0, 10)
    val cappedBase = baseDelayMs.coerceAtLeast(0L)
    val exp = (cappedBase * (1L shl shift)).let { value ->
        if (value < 0L) maxDelayMs else value.coerceAtMost(maxDelayMs)
    }
    val factor = 1.0 + (jitterRandom.coerceIn(0.0, 1.0) * 2.0 - 1.0) * RETRY_JITTER_FACTOR
    return (exp * factor).toLong().coerceIn(0L, maxDelayMs)
}

/** Short, clear English error message naming the failing page (1-based) and the reason. */
internal fun formatPageError(pageIndex: Int, error: Throwable): String {
    val pageNum = pageIndex + 1
    findInChain(error) { it is SiteCheckException }?.let { return it.message.orEmpty() }
    val http = findHttpException(error)
    val reason = when {
        http != null -> when (http.code) {
            429 -> "too many requests (429)"
            408 -> "request timed out (408)"
            403 -> "access denied (403)"
            404 -> "not found (404)"
            410 -> "link expired (410)"
            in 500..599 -> "server error ${http.code}"
            else -> "HTTP error ${http.code}"
        }
        findInChain(error) { it is InvalidImageException } != null ->
            (findInChain(error) { it is InvalidImageException } as InvalidImageException).shortReason
        findInChain(error) { it is SocketTimeoutException } != null -> "connection timed out"
        findInChain(error) { it is UnknownHostException } != null -> "host unreachable"
        findInChain(error) { it is ConnectException } != null -> "connection failed"
        findInChain(error) { it is IOException } != null -> "network error"
        else -> {
            val root = generateSequence(error) { it.cause }.last()
            (root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName).take(60)
        }
    }
    return "Page $pageNum: $reason"
}

/** Detects HTML, XML, or JSON error payloads after skipping optional UTF-8 BOM and whitespace. */
internal fun looksLikeTextErrorPage(header: ByteArray, length: Int): Boolean {
    var i = 0
    if (length >= 3 &&
        (header[0].toInt() and 0xFF) == 0xEF &&
        (header[1].toInt() and 0xFF) == 0xBB &&
        (header[2].toInt() and 0xFF) == 0xBF
    ) {
        i = 3
    }
    while (i < length) {
        val b = header[i].toInt() and 0xFF
        if (b == ' '.code || b == '\t'.code || b == '\r'.code || b == '\n'.code) {
            i++
            continue
        }
        return b == '<'.code || b == '{'.code || b == '['.code
    }
    return false
}

/** Recognizes common manga image formats from their magic bytes. */
internal fun detectImageFormat(header: ByteArray, length: Int): ImageFormat? {
    if (length >= 3 &&
        (header[0].toInt() and 0xFF) == 0xFF &&
        (header[1].toInt() and 0xFF) == 0xD8 &&
        (header[2].toInt() and 0xFF) == 0xFF
    ) {
        return ImageFormat.JPEG
    }
    if (length >= 8 &&
        (header[0].toInt() and 0xFF) == 0x89 &&
        header[1] == 0x50.toByte() &&
        header[2] == 0x4E.toByte() &&
        header[3] == 0x47.toByte() &&
        header[4] == 0x0D.toByte() &&
        header[5] == 0x0A.toByte() &&
        header[6] == 0x1A.toByte() &&
        header[7] == 0x0A.toByte()
    ) {
        return ImageFormat.PNG
    }
    if (length >= 6 &&
        header[0] == 'G'.code.toByte() &&
        header[1] == 'I'.code.toByte() &&
        header[2] == 'F'.code.toByte() &&
        header[3] == '8'.code.toByte() &&
        (header[4] == '7'.code.toByte() || header[4] == '9'.code.toByte()) &&
        header[5] == 'a'.code.toByte()
    ) {
        return ImageFormat.GIF
    }
    if (length >= 12 &&
        header[0] == 'R'.code.toByte() &&
        header[1] == 'I'.code.toByte() &&
        header[2] == 'F'.code.toByte() &&
        header[3] == 'F'.code.toByte() &&
        header[8] == 'W'.code.toByte() &&
        header[9] == 'E'.code.toByte() &&
        header[10] == 'B'.code.toByte() &&
        header[11] == 'P'.code.toByte()
    ) {
        return ImageFormat.WEBP
    }
    if (length >= 12 &&
        header[4] == 'f'.code.toByte() &&
        header[5] == 't'.code.toByte() &&
        header[6] == 'y'.code.toByte() &&
        header[7] == 'p'.code.toByte()
    ) {
        val brand = String(header, 8, 4, Charsets.US_ASCII)
        return when (brand) {
            "avif", "avis" -> ImageFormat.AVIF
            "mif1", "msf1", "heic", "heix", "hevc", "hevx" -> ImageFormat.HEIF
            else -> null
        }
    }
    return null
}

/**
 * Validates a saved image file using header checks and an optional [boundsChecker]
 * (on Android, `BitmapFactory` with `inJustDecodeBounds = true` checking `outWidth`/`outHeight`).
 */
internal fun validateImageFile(
    file: File,
    boundsChecker: ((File) -> Boolean)? = null,
): ImageValidationResult {
    if (!file.exists() || file.length() <= 0L) {
        return ImageValidationResult.Invalid("empty image")
    }
    val header = ByteArray(32)
    val bytesRead = try {
        file.inputStream().use { input ->
            var total = 0
            while (total < header.size) {
                val n = input.read(header, total, header.size - total)
                if (n <= 0) break
                total += n
            }
            total
        }
    } catch (_: IOException) {
        return ImageValidationResult.Invalid("could not read image")
    }
    if (bytesRead <= 0) {
        return ImageValidationResult.Invalid("empty image")
    }
    if (looksLikeTextErrorPage(header, bytesRead)) {
        return ImageValidationResult.Invalid("error page instead of image")
    }
    val format = detectImageFormat(header, bytesRead)
    if (format != null) {
        if (boundsChecker == null) return ImageValidationResult.Valid
        if (boundsChecker(file)) return ImageValidationResult.Valid
        return if (format.requiresStrictBounds) {
            ImageValidationResult.Invalid("invalid image")
        } else {
            ImageValidationResult.Valid
        }
    }
    if (boundsChecker != null && boundsChecker(file)) {
        return ImageValidationResult.Valid
    }
    return ImageValidationResult.Invalid("invalid image")
}

/** Splits `0 until pageCount` into already-valid pages to keep and missing/invalid pages to fetch. */
internal fun selectPagesToDownload(
    dir: File,
    pageCount: Int,
    validator: (File) -> ImageValidationResult = { validateImageFile(it) },
): ResumePlan {
    val valid = ArrayList<Int>(pageCount)
    val missing = ArrayList<Int>(pageCount)
    for (i in 0 until pageCount) {
        val file = File(dir, i.toString())
        if (validator(file) is ImageValidationResult.Valid) {
            valid.add(i)
        } else {
            missing.add(i)
        }
    }
    return ResumePlan(validIndices = valid, missingIndices = missing)
}

/** Atomically replaces [dest] with [tmp] inside the same directory, with safe fallbacks. */
internal fun moveAtomically(tmp: File, dest: File): Boolean {
    return try {
        Files.move(
            tmp.toPath(),
            dest.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        true
    } catch (_: AtomicMoveNotSupportedException) {
        try {
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: Exception) {
            if (dest.exists()) dest.delete()
            tmp.renameTo(dest)
        }
    } catch (_: Exception) {
        false
    }
}

/** Streams [input] into [partFile] using a fixed [STREAM_BUFFER_BYTES] buffer. Returns bytes written. */
internal fun streamToFile(input: InputStream, partFile: File, bufferSize: Int = STREAM_BUFFER_BYTES): Long {
    var total = 0L
    val buffer = ByteArray(bufferSize)
    partFile.outputStream().use { out ->
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
        out.flush()
    }
    return total
}

/**
 * Downloads all missing or invalid pages of a chapter into [dir]:
 * - Keeps already-valid pages (resume).
 * - Resolves missing image URLs ahead of time through a bounded prefetch channel.
 * - Downloads up to [maxPagesPerChapter] pages in parallel, bounded across chapters by [globalLimiter].
 * - Retries transient failures (`IOException`, timeouts, HTTP 408/429/5xx, invalid payloads) with
 *   exponential backoff + jitter and honours `Retry-After`.
 * - Refreshes the image URL once on HTTP 403/404/410 before giving up.
 * - Streams to `<i>.part`, validates the saved image, then atomically renames to `<i>`.
 * - Reports strictly monotonic progress via [onProgress].
 *
 * Throws [ChapterDownloadException] if any page cannot be downloaded validly, so the caller only
 * writes the `.done` marker when this returns normally.
 */
internal suspend fun downloadChapterPages(
    dir: File,
    pageCount: Int,
    initialImageUrl: (Int) -> String?,
    resolveImageUrl: suspend (Int) -> String,
    fetchImage: suspend (index: Int, imageUrl: String, onStream: (InputStream) -> Long) -> Long,
    validator: (File) -> ImageValidationResult,
    globalLimiter: Semaphore,
    maxPagesPerChapter: Int = MAX_PAGES_PER_CHAPTER,
    maxAttempts: Int = MAX_PAGE_ATTEMPTS,
    baseDelayMs: Long = BASE_RETRY_DELAY_MS,
    maxDelayMs: Long = MAX_RETRY_DELAY_MS,
    maxRetryAfterMs: Long = MAX_RETRY_AFTER_MS,
    nowMs: () -> Long = { System.currentTimeMillis() },
    jitterRandom: () -> Double = { Random.nextDouble() },
    delayFn: suspend (Long) -> Unit = { delay(it) },
    isCancelled: () -> Boolean,
    onProgress: (done: Int, total: Int) -> Unit,
): ChapterDownloadStats {
    val attempt = currentCoroutineContext().job
    fun stopped() = !attempt.isActive || isCancelled()
    if (pageCount <= 0) throw ChapterDownloadException("No pages")
    dir.mkdirs()
    val resume = selectPagesToDownload(dir, pageCount, validator)
    val validFlags = BooleanArray(pageCount)
    for (idx in resume.validIndices) validFlags[idx] = true

    val completedCount = AtomicInteger(resume.validIndices.size)
    val fetchedCount = AtomicInteger(0)
    val bytesDownloaded = AtomicLong(0L)
    val firstError = AtomicReference<ChapterDownloadException?>(null)

    onProgress(resume.validIndices.size, pageCount)

    if (resume.missingIndices.isNotEmpty()) {
        val workers = maxPagesPerChapter.coerceAtLeast(1).coerceAtMost(resume.missingIndices.size)
        val queue = Channel<Pair<Int, Result<String>>>(capacity = URL_PREFETCH_BUFFER)

        suspend fun resolveWithRetry(index: Int): String {
            var attempt = 0
            while (true) {
                if (stopped()) throw CancellationException("cancelled")
                try {
                    val url = resolveImageUrl(index)
                    if (url.isBlank()) throw IOException("Empty image URL")
                    return url
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (stopped()) throw CancellationException("cancelled")
                    val retryable = isRetryablePageError(e)
                    if (!retryable || attempt + 1 >= maxAttempts) {
                        throw ChapterDownloadException(formatPageError(index, e), index, e)
                    }
                    val waitMs = computeRetryDelayMs(
                        attempt = attempt,
                        retryAfterHeader = findHttpException(e)?.retryAfter,
                        nowMs = nowMs(),
                        jitterRandom = jitterRandom(),
                        baseDelayMs = baseDelayMs,
                        maxDelayMs = maxDelayMs,
                        maxRetryAfterMs = maxRetryAfterMs,
                    )
                    delayFn(waitMs)
                    attempt++
                }
            }
        }

        suspend fun downloadSinglePage(index: Int, startUrl: String) {
            var currentUrl = startUrl
            var urlRefreshed = false
            var attempt = 0
            val dest = File(dir, index.toString())
            val tmp = File(dir, "$index.part")

            while (true) {
                if (stopped()) throw CancellationException("cancelled")
                try {
                    val written = globalLimiter.withPermit {
                        if (stopped()) throw CancellationException("cancelled")
                        val bytes = fetchImage(index, currentUrl) { stream ->
                            streamToFile(stream, tmp, STREAM_BUFFER_BYTES)
                        }
                        when (val result = validator(tmp)) {
                            ImageValidationResult.Valid -> Unit
                            is ImageValidationResult.Invalid -> {
                                tmp.delete()
                                throw InvalidImageException(result.reason)
                            }
                        }
                        if (!moveAtomically(tmp, dest)) {
                            tmp.delete()
                            throw IOException("Could not save page ${index + 1}")
                        }
                        bytes
                    }
                    validFlags[index] = true
                    bytesDownloaded.addAndGet(written)
                    fetchedCount.incrementAndGet()
                    val done = completedCount.incrementAndGet().coerceAtMost(pageCount)
                    onProgress(done, pageCount)
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (stopped()) throw CancellationException("cancelled")
                    withContext(NonCancellable) {
                        if (tmp.exists()) tmp.delete()
                    }
                    val http = findHttpException(e)
                    if (http != null && isExpiredUrlCode(http.code) && !urlRefreshed) {
                        val refreshed = try {
                            resolveWithRetry(index)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                        if (!refreshed.isNullOrBlank()) {
                            urlRefreshed = true
                            currentUrl = refreshed
                            attempt = 0
                            continue
                        }
                        throw ChapterDownloadException(formatPageError(index, e), index, e)
                    }
                    val retryable = isRetryablePageError(e)
                    if (!retryable || attempt + 1 >= maxAttempts) {
                        throw ChapterDownloadException(formatPageError(index, e), index, e)
                    }
                    val waitMs = computeRetryDelayMs(
                        attempt = attempt,
                        retryAfterHeader = http?.retryAfter,
                        nowMs = nowMs(),
                        jitterRandom = jitterRandom(),
                        baseDelayMs = baseDelayMs,
                        maxDelayMs = maxDelayMs,
                        maxRetryAfterMs = maxRetryAfterMs,
                    )
                    delayFn(waitMs)
                    attempt++
                }
            }
        }

        coroutineScope {
            val prefetchJob = launch {
                try {
                    for (index in resume.missingIndices) {
                        if (stopped()) throw CancellationException("cancelled")
                        val existing = initialImageUrl(index)?.takeIf { it.isNotBlank() }
                        val resolved = if (existing != null) {
                            Result.success(existing)
                        } else {
                            try {
                                Result.success(resolveWithRetry(index))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                Result.failure(e)
                            }
                        }
                        queue.send(index to resolved)
                    }
                } finally {
                    queue.close()
                }
            }

            val workerJobs = List(workers) {
                launch {
                    for ((index, urlResult) in queue) {
                        if (stopped()) throw CancellationException("cancelled")
                        try {
                            val url = urlResult.getOrThrow()
                            downloadSinglePage(index, url)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: ChapterDownloadException) {
                            firstError.compareAndSet(null, e)
                        } catch (e: Throwable) {
                            firstError.compareAndSet(null, ChapterDownloadException(formatPageError(index, e), index, e))
                        }
                    }
                }
            }

            try {
                prefetchJob.join()
                workerJobs.forEach { it.join() }
            } catch (e: CancellationException) {
                prefetchJob.cancel(e)
                workerJobs.forEach { it.cancel(e) }
                throw e
            }
        }
    }

    firstError.get()?.let { throw it }

    for (i in 0 until pageCount) {
        val file = File(dir, i.toString())
        if (!validFlags[i] || !file.exists() || file.length() <= 0L) {
            throw ChapterDownloadException("Page ${i + 1}: missing image", i)
        }
    }

    return ChapterDownloadStats(
        totalPages = pageCount,
        fetchedPages = fetchedCount.get(),
        reusedPages = resume.validIndices.size,
        bytesDownloaded = bytesDownloaded.get(),
    )
}
