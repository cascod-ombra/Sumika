package io.github.cascodombra.sumika.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.ContentMode
import io.github.cascodombra.sumika.MainActivity
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.mode.ModeStore
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.SumikaDatabase
import io.github.cascodombra.sumika.data.UpdateRun
import io.github.cascodombra.sumika.data.hiddenOnlySeries
import io.github.cascodombra.sumika.ui.home.HomePrefs
import java.util.concurrent.TimeUnit

/**
 * Periodic check for new chapters (and, in anime mode, new episodes). It only checks the mode in use,
 * unless "Check both" is on in Settings > Library.
 */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SumikaApplication
        val modes = UpdateScheduler.modesToCheck(applicationContext, app.library.db)
        var newItems = 0
        val titles = LinkedHashSet<String>()
        val db = app.library.db
        if (ContentMode.MANGA in modes) {
            app.extensions.awaitLoaded()
            val result = app.libraryUpdater.run(
                skipCompleted = AppPrefs.skipCompleted(applicationContext),
                background = true,
                quietLessOften = AppPrefs.quietLessOften(applicationContext),
                onlyAutomatic = modes[ContentMode.MANGA] == false,
            )
            // Series kept in hidden categories never show up in a notification, not even as a count.
            val hidden = hiddenOnlySeries(
                db.categories().linksOnce(),
                db.categories().allOnce().filter { it.hidden }.map { it.id }.toSet(),
                { it.mangaId }, { it.categoryId },
            )
            val shown = result.found.filterNot { it.chapter.mangaId in hidden }
            newItems += shown.size
            shown.mapTo(titles) { it.mangaTitle }
        }
        if (ContentMode.ANIME in modes) {
            // The anime engine sleeps in manga mode: woken only for this check, then put back to sleep.
            app.withAnimeEngineHold { engine ->
                engine.extensions.awaitLoaded()
                val result = engine.updater.run(
                    skipCompleted = AppPrefs.skipCompleted(applicationContext),
                    background = true,
                    quietLessOften = AppPrefs.quietLessOften(applicationContext),
                    onlyAutomatic = modes[ContentMode.ANIME] == false,
                )
                val hidden = hiddenOnlySeries(
                    db.animeCategories().linksOnce(),
                    db.animeCategories().allOnce().filter { it.hidden }.map { it.id }.toSet(),
                    { it.animeId }, { it.categoryId },
                )
                val shown = result.found.filterNot { it.episode.animeId in hidden }
                newItems += shown.size
                shown.mapTo(titles) { it.animeTitle }
            }
        }
        if (newItems > 0) notifyNew(newItems, titles.toList())
        // Only now: if Android had stopped the job before this point, the next one would announce them.
        if (ContentMode.MANGA in modes) UpdateRun(applicationContext, UpdateRun.MANGA).announced()
        if (ContentMode.ANIME in modes) UpdateRun(applicationContext, UpdateRun.ANIME).announced()
        return Result.success()
    }

    private fun notifyNew(count: Int, titles: List<String>) {
        val ctx = applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_UPDATES, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val heading = ctx.resources.getQuantityString(R.plurals.notify_new_items, count, count)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(heading)
            .setContentText(titles.take(4).joinToString(", "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(titles.take(8).joinToString("\n")))
            .setContentIntent(open)
            .setAutoCancel(true)
            .hideTitlesWhenLocked(ctx, heading)
            .build()
        NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, n)
    }

    companion object {
        /**
         * With the app lock on, the phone's lock screen shows only [publicTitle], never series names:
         * whoever picks up the phone must not learn what is being read or watched.
         */
        fun NotificationCompat.Builder.hideTitlesWhenLocked(ctx: Context, publicTitle: String): NotificationCompat.Builder {
            if (!AppPrefs.appLockEnabled(ctx)) return this
            val public = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(publicTitle)
                .build()
            return setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
        }

        const val CHANNEL = "updates"
        private const val NOTIFICATION_ID = 1001

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, ctx.getString(R.string.notify_channel_updates), NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
        }
    }
}

/** Schedules or cancels the periodic update check from the user's settings. */
object UpdateScheduler {
    private const val WORK = "library-updates"

    /**
     * The sides to check: true for the whole library, false for the series with automatic downloads only, which are
     * looked at also while the other side is in use. With one side only in Settings › Home, the hidden one is never
     * checked, not even with "Check both" on.
     */
    suspend fun modesToCheck(context: Context, db: SumikaDatabase): Map<ContentMode, Boolean> {
        HomePrefs.switch(context).only?.let { return mapOf(it to true) }
        if (AppPrefs.checkBothModes(context)) return ContentMode.entries.associateWith { true }
        val inUse = ModeStore.get(context)
        val other = ContentMode.entries.first { it != inUse }
        val automatic = if (other == ContentMode.ANIME) db.anime().autoDownloadsOnce().isNotEmpty() else db.manga().autoDownloadsOnce().isNotEmpty()
        return if (automatic) mapOf(inUse to true, other to false) else mapOf(inUse to true)
    }

    /** Runs the same background job once, now (debug builds only: used to test the worker for real). */
    fun runOnceNow(context: Context) {
        WorkManager.getInstance(context).enqueue(androidx.work.OneTimeWorkRequestBuilder<UpdateWorker>().build())
    }

    fun apply(context: Context) {
        val hours = AppPrefs.updateHours(context)
        val wm = WorkManager.getInstance(context)
        if (hours <= 0) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val constraints = Constraints.Builder()
            // "Only on Wi-Fi" = a network that is not metered (metered Wi-Fi counts as mobile data).
            .setRequiredNetworkType(if (AppPrefs.updateWifiOnly(context)) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(hours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints)
            .setInitialDelay(hours.toLong(), TimeUnit.HOURS)
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
