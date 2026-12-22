package io.github.cascodombra.sumika.ui.common

import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.data.MigrationOptions
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Searches run at most four at a time, so a long source list does not flood the network. */
private val migrateLimit = Semaphore(4)

/**
 * Move a series to another source: search its title on every other source shown in Explore,
 * pick the right result, choose what to carry over. Works for manga and anime: the caller passes
 * how to search, how to draw a result and how to migrate.
 *
 * @param S a source, @param T a search result of that source.
 */
@Composable
fun <S, T> MigrateScreen(
    title: String,
    fromSource: String,
    sources: List<S>,
    sourceId: (S) -> Long,
    sourceName: (S) -> String,
    search: suspend (S, String) -> List<T>,
    resultKey: (T) -> String,
    resultTitle: (T) -> String,
    card: @Composable (S, T, () -> Unit) -> Unit,
    withCategories: Boolean,
    migrate: suspend (S, T, MigrationOptions) -> Long,
    onDone: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val clean = remember(title) { searchTitle(title) }
    var query by remember { mutableStateOf(clean) }
    var searched by remember { mutableStateOf(clean) }
    var picked by remember { mutableStateOf<Pair<S, T>?>(null) }
    BackHandler(onBack = onDismiss)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(SumikaColors.background).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), tint = SumikaColors.textPrimary) }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.migrate_title), color = SumikaColors.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Black)
                    Text(stringResource(R.string.migrate_from, fromSource), color = SumikaColors.textSecondary, fontSize = 13.sp)
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null, tint = SumikaColors.textSecondary) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) searched = query.trim() }),
                shape = RoundedCornerShape(50),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = SumikaColors.textPrimary, unfocusedTextColor = SumikaColors.textPrimary,
                    focusedBorderColor = SumikaColors.accent, unfocusedBorderColor = SumikaColors.textPrimary.copy(alpha = 0.15f),
                    cursorColor = SumikaColors.accent,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            Text(
                stringResource(R.string.migrate_hint), color = SumikaColors.textSecondary, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            if (sources.isEmpty()) {
                Text(stringResource(R.string.migrate_no_sources), color = SumikaColors.textPrimary, modifier = Modifier.padding(20.dp))
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                items(sources, key = { "${sourceId(it)}:$searched" }) { s ->
                    SourceResults(s, searched, sourceName, search, resultKey, card) { picked = s to it }
                }
            }
        }
        picked?.let { (s, t) ->
            ConfirmMigration(resultTitle(t), sourceName(s), withCategories, onCancel = { picked = null }) { options -> migrate(s, t, options) }
                ?.let { onDone(it) }
        }
    }
}

@Composable
private fun <S, T> SourceResults(
    source: S,
    query: String,
    sourceName: (S) -> String,
    search: suspend (S, String) -> List<T>,
    resultKey: (T) -> String,
    card: @Composable (S, T, () -> Unit) -> Unit,
    onPick: (T) -> Unit,
) {
    val result by produceState<Result<List<T>>?>(null, source, query) {
        value = try {
            Result.success(migrateLimit.withPermit { search(source, query) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }
    val list = result?.getOrNull().orEmpty()
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(sourceName(source), color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(
                when {
                    result == null -> stringResource(R.string.global_searching)
                    result!!.isFailure -> stringResource(R.string.global_failed)
                    else -> androidx.compose.ui.res.pluralStringResource(R.plurals.global_count, list.size, list.size)
                },
                color = SumikaColors.textSecondary, fontSize = 13.sp,
            )
        }
        if (list.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
                items(list.take(12), key = { resultKey(it) }) { t ->
                    Box(Modifier.width(108.dp)) { card(source, t) { onPick(t) } }
                }
            }
        }
    }
}

/**
 * "Migrate to …?" with what to carry over. Returns the new id once the migration has run,
 * null while it is open or running.
 */
@Composable
private fun ConfirmMigration(
    title: String,
    source: String,
    withCategories: Boolean,
    onCancel: () -> Unit,
    run: suspend (MigrationOptions) -> Long,
): Long? {
    val scope = rememberCoroutineScope()
    var chapters by remember { mutableStateOf(true) }
    var categories by remember { mutableStateOf(true) }
    var keep by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<Long?>(null) }
    val emptyTarget = stringResource(R.string.migrate_empty_target, source)
    if (done != null) return done
    GlassDialog(
        onDismissRequest = { if (!busy) onCancel() },
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.migrate_confirm_title), color = SumikaColors.textPrimary) },
        text = {
            Column {
                Text(title, color = SumikaColors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(source, color = SumikaColors.textSecondary, fontSize = 13.sp)
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.migrate_include), color = SumikaColors.textPrimary, fontWeight = FontWeight.SemiBold)
                Check(stringResource(R.string.migrate_chapters), chapters, !busy) { chapters = it }
                if (withCategories) Check(stringResource(R.string.migrate_categories), categories, !busy) { categories = it }
                Spacer(Modifier.height(8.dp))
                Check(stringResource(R.string.migrate_keep), keep, !busy) { keep = it }
                Text(
                    stringResource(if (keep) R.string.migrate_keep_on else R.string.migrate_keep_off),
                    color = SumikaColors.textSecondary, fontSize = 12.sp,
                )
                error?.let { Text(it, color = SumikaColors.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        done = run(MigrationOptions(chapters, categories && withCategories, keep))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        error = if (e is io.github.cascodombra.sumika.data.EmptyMigrationTarget) emptyTarget
                        else generateSequence(e) { it.cause }.last().let { it.message ?: it.javaClass.simpleName }
                    } finally {
                        busy = false
                    }
                }
            }) {
                if (busy) CircularProgressIndicator(color = SumikaColors.accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                else Text(stringResource(R.string.migrate_start), color = SumikaColors.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onCancel) { Text(stringResource(R.string.cancel), color = SumikaColors.textPrimary) } },
    )
    return null
}

@Composable
private fun Check(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = SumikaColors.accent, checkmarkColor = SumikaColors.onAccent),
        )
        Text(label, color = SumikaColors.textPrimary, fontSize = 15.sp)
    }
}

/**
 * The title to search on other sources: without the tags sites add, like "(ITA)", "[SUB ITA]" or
 * "(TV)", which other sites do not use. Falls back to the full title if nothing would be left.
 */
internal fun searchTitle(title: String): String =
    title.replace(Regex("""\s*[\(\[][^\)\]]{1,12}[\)\]]\s*$"""), "").trim().ifBlank { title.trim() }
