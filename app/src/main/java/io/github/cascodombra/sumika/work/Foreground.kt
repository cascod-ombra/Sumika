package io.github.cascodombra.sumika.work

import android.app.ActivityManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import kotlinx.coroutines.CancellationException

/** Android refused the foreground after all: the job must end and be asked for again (see [tryForeground]). */
internal class ForegroundRefused(cause: Throwable) : Exception(cause)

/**
 * Tapping an action of a notification lets the app start a foreground service from the background for a
 * few seconds, but the process does not look any more important meanwhile. Without this, a download
 * resumed from its notification would run without one, and so without a way to pause it again.
 * One for each queue: the other one, if running in the background, must not try and be refused.
 */
internal class NotificationTap(private val now: () -> Long = SystemClock::elapsedRealtime) {
    @Volatile private var at: Long? = null

    fun happened() { at = now() }
    fun justHappened() = at?.let { now() - it < WINDOW_MS } == true

    private companion object {
        const val WINDOW_MS = 8_000L
    }
}

/**
 * Shows [info] and moves this job to the foreground, or returns false when the app is in the background:
 * since Android 12 it is not allowed there, which is where a download that was waiting for the network
 * starts. The job then goes on as an ordinary one: Android stops it after about ten minutes and
 * WorkManager starts it again, and finished pages are kept.
 *
 * It must not simply try and see: once refused, WorkManager still counts the job as a foreground one and
 * no longer stops it, not even when the Wi-Fi it asked for is gone. If that happens anyway (the app left
 * the screen in that very moment) this throws [ForegroundRefused], and the job should ask for a retry.
 */
internal suspend fun CoroutineWorker.tryForeground(info: ForegroundInfo, tap: NotificationTap? = null): Boolean {
    if (Build.VERSION.SDK_INT >= 31 && tap?.justHappened() != true) {
        val process = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        if (process.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) return false
    }
    try {
        setForeground(info)
        return true
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException, which only exists from API 31.
        Log.w("Foreground", "Refused: ${e.message}")
        throw ForegroundRefused(e)
    }
}
