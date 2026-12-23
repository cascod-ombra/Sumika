package io.github.cascodombra.sumika.ui.reader

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.GlassSheet
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.DarkColors
import io.github.cascodombra.sumika.reader.ImageType
import io.github.cascodombra.sumika.reader.PageExport
import io.github.cascodombra.sumika.reader.PageLoader
import io.github.cascodombra.sumika.reader.PageState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pages to act on: two when they are read side by side, with the one that was pressed first in [chosen]. */
internal class PagePick(val pages: List<Int>, val chosen: Int)

/** Save or share the page being read. Opened by holding a finger on it, or from the button over the page bar. */
@Composable
internal fun PageSheet(loader: PageLoader, pick: PagePick, series: String, chapter: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember(pick) { mutableIntStateOf(pick.chosen) }
    val state by loader.state(page).collectAsState()
    val file = (state as? PageState.Ready)?.file
    val type by produceState(ImageType.JPEG, file) {
        if (file != null) value = withContext(Dispatchers.IO) { runCatching { ImageType.of(file) }.getOrDefault(ImageType.JPEG) }
    }
    var busy by remember { mutableStateOf(false) }
    val saved = stringResource(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) R.string.page_saved_gallery else R.string.page_saved)
    val failed = stringResource(R.string.page_export_failed)

    fun run(done: String?, work: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                // From another thread: the page can weigh several MB.
                withContext(Dispatchers.IO) { work() }
                if (done != null) Toast.makeText(context, done, Toast.LENGTH_SHORT).show()
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Sumika", "Could not export a page", e)
                Toast.makeText(context, failed, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }
    // Before Android 10 writing in the gallery needs a permission over every file: the user picks the place instead.
    val pickPlace = rememberLauncherForActivityResult(remember(type) { ActivityResultContracts.CreateDocument(type.mime) }) { uri ->
        if (uri != null && file != null) run(saved) { PageExport.saveTo(context, file, uri) }
    }

    GlassSheet(onDismissRequest = onDismiss, dark = true) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(width = 84.dp, height = 118.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.08f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (file != null) AsyncImage(file, null, contentScale = ContentScale.Fit, modifier = Modifier.matchParentSize())
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.reader_page_of, page + 1, loader.pages.size), color = DarkColors.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(series, color = DarkColors.textSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(chapter, color = DarkColors.textSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (pick.pages.size > 1) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pick.pages.forEach { p -> PillChip(stringResource(R.string.reader_page_short, p + 1), p == page) { page = p } }
                        }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val enabled = file != null && !busy
                val name = remember(series, chapter, page, type) { PageExport.fileName(series, chapter, page, type) }
                PageAction(SumikaIcons.Download, stringResource(R.string.page_save), enabled, Modifier.weight(1f)) {
                    val f = file ?: return@PageAction
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) run(saved) { PageExport.saveToGallery(context, f, name, type.mime) }
                    else runCatching { pickPlace.launch(name) }.onFailure { Toast.makeText(context, failed, Toast.LENGTH_LONG).show() }
                }
                PageAction(SumikaIcons.Share, stringResource(R.string.page_share), enabled, Modifier.weight(1f)) {
                    val f = file ?: return@PageAction
                    run(null) { context.startActivity(PageExport.share(context, f, name, type.mime)) }
                }
            }
        }
    }
}

@Composable
private fun PageAction(icon: ImageVector, label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tint = DarkColors.textPrimary.copy(alpha = if (enabled) 1f else 0.4f)
    Row(
        modifier.clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.10f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 54.dp).fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, color = tint, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
