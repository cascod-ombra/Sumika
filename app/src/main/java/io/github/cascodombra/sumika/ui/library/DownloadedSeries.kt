package io.github.cascodombra.sumika.ui.library

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.MangaEntity
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.download.SeriesFiles

/** [name] is null for a chapter the source no longer lists: its files are still here. */
internal data class DownloadedChapter(val id: Long, val name: String?, val bytes: Long)

/** [title] is null if the series itself is no longer known. */
internal data class DownloadedSeries(
    val id: Long,
    val title: String?,
    val inLibrary: Boolean,
    val chapters: List<DownloadedChapter>,
) {
    val files get() = SeriesFiles(chapters.size, chapters.sumOf { it.bytes })
}

/** Everything on [disk] with its names, by title; chapters in reading order, those no longer listed last. */
internal fun downloadedSeries(
    disk: Map<Long, Map<Long, Long>>,
    manga: List<MangaEntity>,
    chapters: List<ChapterEntity>,
): List<DownloadedSeries> {
    val series = manga.associateBy { it.id }
    val names = chapters.associateBy { it.id }
    return disk.map { (id, files) ->
        DownloadedSeries(
            id, series[id]?.title, series[id]?.favorite == true,
            files.entries.sortedWith(
                compareBy({ it.key !in names }, { names[it.key]?.number ?: 0f }, { -(names[it.key]?.sourceOrder ?: 0) }, { it.key }),
            ).map { (chapter, bytes) -> DownloadedChapter(chapter, names[chapter]?.name, bytes) },
        )
    }.sortedWith(compareBy({ it.title == null }, { it.title?.lowercase() }, { it.id }))
}

@Composable
internal fun filesLabel(files: SeriesFiles): String =
    pluralStringResource(R.plurals.manga_chapters, files.count, files.count) + " · " +
        Formatter.formatShortFileSize(LocalContext.current, files.bytes)

/** A tap opens the series, the arrow shows its chapters. */
@Composable
internal fun DownloadedSeriesRow(series: DownloadedSeries, open: Boolean, onOpenSeries: () -> Unit, onToggle: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = series.title != null, onClick = onOpenSeries)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                series.title ?: stringResource(R.string.downloads_unknown_series), color = SumikaColors.textPrimary,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val files = filesLabel(series.files)
            Text(
                if (series.inLibrary) files else files + " · " + stringResource(R.string.downloads_not_in_library),
                color = SumikaColors.textSecondary, fontSize = 12.sp,
            )
        }
        IconButton(onClick = onToggle) {
            Icon(
                if (open) SumikaIcons.Up else SumikaIcons.Down,
                stringResource(if (open) R.string.downloads_hide_chapters else R.string.downloads_show_chapters), tint = SumikaColors.textSecondary,
            )
        }
        IconButton(onClick = onDelete) {
            Icon(SumikaIcons.Delete, stringResource(R.string.downloads_delete_series), tint = SumikaColors.textSecondary)
        }
    }
}

@Composable
internal fun DownloadedChapterRow(chapter: DownloadedChapter, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 28.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                chapter.name ?: stringResource(R.string.downloads_unlisted_chapter),
                color = SumikaColors.textPrimary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(Formatter.formatShortFileSize(LocalContext.current, chapter.bytes), color = SumikaColors.textSecondary, fontSize = 12.sp)
        }
        IconButton(onClick = onDelete) {
            Icon(SumikaIcons.Delete, stringResource(R.string.download_delete), tint = SumikaColors.textSecondary)
        }
    }
}

/** Series in hidden categories, all together and without names, until they are shown. */
@Composable
internal fun HiddenDownloadsRow(files: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.auto_download_hidden), color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(files, color = SumikaColors.textSecondary, fontSize = 12.sp)
    }
}

@Composable
internal fun DeleteSeriesDownloadsDialog(series: DownloadedSeries, onDismiss: () -> Unit, onDelete: () -> Unit) {
    GlassDialog(
        onDismissRequest = onDismiss,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.downloads_delete_series_title), color = SumikaColors.textPrimary) },
        text = {
            Text(
                stringResource(
                    R.string.downloads_delete_series_body,
                    series.title ?: stringResource(R.string.downloads_unknown_series), filesLabel(series.files),
                ),
                color = SumikaColors.textSecondary,
            )
        },
        confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.delete), color = SumikaColors.danger, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = SumikaColors.textSecondary) } },
    )
}
