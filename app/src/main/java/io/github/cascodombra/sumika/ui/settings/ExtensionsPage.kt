package io.github.cascodombra.sumika.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.designsystem.components.GroupTitle
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.PageHeader
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.extension.Extension
import io.github.cascodombra.sumika.extension.ExtensionManager
import io.github.cascodombra.sumika.extension.Problem
import io.github.cascodombra.sumika.extension.repo.Available
import io.github.cascodombra.sumika.extension.repo.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Estensioni, come in Tachimanga/Mihon: si incolla il link di un repository, Sumika ne scarica
 * l'elenco e le estensioni si installano con un tocco. Restano dentro Sumika, non in Android.
 * Si può anche installare un APK da file.
 */
@Composable
internal fun ExtensionsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    // The page follows the mode chosen in Home: manga extensions, or anime ones (Aniyomi format).
    val mode by remember { io.github.cascodombra.sumika.mode.ModeStore.flow(context) }.collectAsStateWithLifecycle(null)
    val anime = mode == io.github.cascodombra.sumika.ContentMode.ANIME
    val manager = remember(anime) { if (anime) app.animeEngine().extensions else app.extensions }
    val installed by manager.extensions.collectAsStateWithLifecycle()
    val stores by manager.stores.collectAsStateWithLifecycle()
    val available by manager.available.collectAsStateWithLifecycle()
    val refreshing by manager.refreshing.collectAsStateWithLifecycle()
    val storeErrors by manager.storeErrors.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val texts = problemTexts()
    val genericError = stringResource(R.string.ext_err_network)
    val movedToAnime = stringResource(R.string.ext_store_moved_anime)
    val movedToManga = stringResource(R.string.ext_store_moved_manga)

    var message by remember { mutableStateOf<String?>(null) }
    val working = remember { mutableStateMapOf<String, Boolean>() }
    var addOpen by rememberSaveable { mutableStateOf(false) }
    var storePreview by remember { mutableStateOf<Store?>(null) }
    var pendingFile by remember { mutableStateOf<ExtensionManager.Prepared.Ready?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val deviceLocale = LocalConfiguration.current.locales[0]
    val deviceLang = deviceLocale.language
    var lang by rememberSaveable { mutableStateOf(deviceLang) }
    var showNsfw by rememberSaveable { mutableStateOf(false) }

    fun explain(e: Throwable): String = when (e) {
        is ExtensionManager.InstallException -> texts(e.problem)
        else -> e.message?.let { "$genericError ($it)" } ?: genericError
    }

    fun run(key: String, block: suspend () -> Unit) {
        working[key] = true
        message = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = explain(e)
            } finally {
                working.remove(key)
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            run("file") {
                when (val result = manager.prepare(uri)) {
                    is ExtensionManager.Prepared.Rejected -> message = texts(result.problem)
                    is ExtensionManager.Prepared.Ready ->
                        if (result.needsTrust) pendingFile = result else manager.install(result, trustKey = false)
                }
            }
        }
    }

    val installedByPkg = installed.associateBy { it.info.pkg }
    val languages = remember(available) {
        val all = available.flatMap { it.languages }.toSet()
        listOf(deviceLang, "en", "all").distinct().filter { it in all }
    }
    val shown = remember(available, installed, query, lang, showNsfw) {
        available.filter { a ->
            a.pkg !in installedByPkg &&
                (showNsfw || !a.nsfw) &&
                (lang == ANY || lang in a.languages || "all" in a.languages) &&
                (query.isBlank() || a.name.contains(query.trim(), ignoreCase = true))
        }
    }

    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = LocalBarInset.current + 24.dp)) {
        item { PageHeader(stringResource(if (anime) R.string.anime_extensions_title else R.string.settings_extensions), stringResource(R.string.back), onBack) }
        item {
            if (anime) Text(stringResource(R.string.anime_extensions_hint), color = SumikaColors.accent, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            Text(stringResource(R.string.ext_intro_body), color = SumikaColors.textSecondary, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp))
            message?.let { Text(it, color = SumikaColors.accent, fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp)) }
        }

        // Repository
        item { SectionHeader(stringResource(R.string.ext_repos)) { if (stores.isNotEmpty()) RefreshButton(refreshing) { scope.launch { manager.refreshAvailable() } } } }
        if (stores.isEmpty()) {
            item { Text(stringResource(R.string.ext_repos_empty), color = SumikaColors.textSecondary, fontSize = 14.sp) }
        }
        items(stores, key = { "s-" + it.indexUrl }) { store ->
            StoreRow(store, storeErrors[store.indexUrl]?.let { "$genericError ($it)" }) { scope.launch { manager.removeStore(store) } }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                Button(
                    onClick = { addOpen = true },
                    colors = ButtonDefaults.buttonColors(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent),
                ) { Text(stringResource(R.string.ext_repo_add), fontWeight = FontWeight.Bold) }
                OutlinedButton(onClick = { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }) {
                    Text(stringResource(R.string.ext_install_file), color = Color.White)
                }
                if (working["file"] == true) Spinner()
            }
        }

        // Installate
        if (installed.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.ext_installed, installed.size)) }
            items(installed, key = { "i-" + it.info.pkg }) { ext ->
                val update = available.firstOrNull { it.pkg == ext.info.pkg && it.versionCode > ext.info.versionCode }
                InstalledRow(
                    ext = ext,
                    iconUrl = ext.info.icon ?: available.firstOrNull { it.pkg == ext.info.pkg }?.iconUrl,
                    detail = when (ext) {
                        is Extension.Loaded -> (ext.sources.size + ext.animeSources.size).let { n -> pluralStringResource(R.plurals.ext_loaded, n, ext.info.versionName, n) }
                        is Extension.Failed -> texts(ext.problem)
                    },
                    updateLabel = update?.let { stringResource(R.string.ext_update_to, it.versionName) },
                    busy = working[ext.info.pkg] == true,
                    onUpdate = { update?.let { u -> run(u.pkg) { manager.installAvailable(u) } } },
                    onRemove = { scope.launch { manager.uninstall(ext.info.pkg) } },
                )
            }
        }

        // Disponibili
        if (available.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.ext_available, shown.size)) }
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.ext_search)) },
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 10.dp)) {
                    items(languages + ANY) { code ->
                        PillChip(languageLabel(code), selected = code == lang) { lang = code }
                    }
                    item { PillChip(stringResource(R.string.ext_show_nsfw), selected = showNsfw) { showNsfw = !showNsfw } }
                }
            }
            items(shown, key = { "a-" + it.store.indexUrl + it.pkg }) { item ->
                AvailableRow(item, manager.supportedLibs, busy = working[item.pkg] == true) { run(item.pkg) { manager.installAvailable(item) } }
            }
        }
    }

    if (addOpen) {
        AddStoreDialog(
            onCancel = { addOpen = false },
            onRead = { link ->
                addOpen = false
                run("store") { storePreview = manager.previewStore(link) }
            },
        )
    }
    storePreview?.let { store ->
        ConfirmStoreDialog(store, onCancel = { storePreview = null }) {
            storePreview = null
            run("store") {
                // A repository of the other kind goes where it belongs, so its extensions can be installed.
                val target = manager.storeKind(store)?.takeIf { it != manager.kind }
                when (target) {
                    null -> manager.addStore(store)
                    io.github.cascodombra.sumika.extension.ExtensionKind.ANIME -> {
                        app.animeEngine().extensions.addStore(store)
                        // In Manga mode the anime engine only woke up to save the repository.
                        if (!anime) app.releaseAnimeEngine()
                        message = movedToAnime
                    }
                    io.github.cascodombra.sumika.extension.ExtensionKind.MANGA -> {
                        app.extensions.addStore(store)
                        message = movedToManga
                    }
                }
            }
        }
    }
    pendingFile?.let { ready ->
        TrustDialog(ready.info, onCancel = {
            pendingFile = null
            ready.apk.delete()
        }) {
            pendingFile = null
            run("file") { manager.install(ready, trustKey = true) }
        }
    }
}

private const val ANY = "*"

/** Guida nel repository GitHub: spiega dove trovare un repository (l'app non ne suggerisce). */
private const val REPO_GUIDE_URL = "https://github.com/cascod-ombra/Sumika/blob/main/docs/EXTENSIONS.md#dove-trovo-un-repository"

@Composable
private fun languageLabel(code: String): String {
    val display = LocalConfiguration.current.locales[0]
    return when (code) {
        ANY -> stringResource(R.string.ext_lang_any)
        "all" -> stringResource(R.string.ext_lang_multi)
        else -> Locale.forLanguageTag(code).getDisplayLanguage(display).replaceFirstChar(Char::uppercase)
    }
}

@Composable
private fun SectionHeader(title: String, action: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 4.dp)) {
        Box(Modifier.weight(1f)) { GroupTitle(title) }
        action()
    }
}

@Composable
private fun RefreshButton(spinning: Boolean, onClick: () -> Unit) {
    if (spinning) {
        Spinner()
    } else {
        IconButton(onClick = onClick) { Icon(Icons.Outlined.Refresh, stringResource(R.string.ext_refresh), tint = Color.White) }
    }
}

@Composable
private fun Spinner() = CircularProgressIndicator(color = SumikaColors.accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))

@Composable
private fun ExtIcon(url: String?, failed: Boolean = false) {
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(SumikaColors.cardSurface),
        contentAlignment = Alignment.Center,
    ) {
        if (failed) {
            Icon(Icons.Outlined.WarningAmber, null, tint = SumikaColors.accent)
        } else if (url.isNullOrBlank()) {
            Icon(Icons.Outlined.Extension, null, tint = Color.White)
        } else {
            AsyncImage(model = url, contentDescription = null, modifier = Modifier.size(40.dp))
        }
    }
}

@Composable
private fun RowTexts(title: String, detail: String, extra: String? = null, modifier: Modifier) {
    Column(modifier) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, color = SumikaColors.textSecondary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (extra != null) Text(extra, color = SumikaColors.accent, fontSize = 12.sp)
    }
}

@Composable
private fun StoreRow(store: Store, error: String?, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(SumikaColors.cardSurface), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Storefront, null, tint = Color.White)
        }
        Spacer(Modifier.width(14.dp))
        RowTexts(store.name, store.indexUrl.substringAfter("://").substringBefore("/"), error, Modifier.weight(1f))
        IconButton(onClick = onRemove) { Icon(Icons.Outlined.Delete, stringResource(R.string.ext_remove), tint = SumikaColors.textSecondary) }
    }
}

@Composable
private fun InstalledRow(
    ext: Extension,
    iconUrl: String?,
    detail: String,
    updateLabel: String?,
    busy: Boolean,
    onUpdate: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ExtIcon(iconUrl, failed = ext is Extension.Failed)
        Spacer(Modifier.width(14.dp))
        RowTexts(ext.name, detail, if (ext.info.nsfw) stringResource(R.string.ext_nsfw) else null, Modifier.weight(1f))
        when {
            busy -> Spinner()
            updateLabel != null -> TextButton(onClick = onUpdate) { Text(updateLabel, color = SumikaColors.accent, fontWeight = FontWeight.Bold) }
        }
        IconButton(onClick = onRemove) { Icon(Icons.Outlined.Delete, stringResource(R.string.ext_remove), tint = SumikaColors.textSecondary) }
    }
}

@Composable
private fun AvailableRow(item: Available, supportedLibs: List<Double>, busy: Boolean, onInstall: () -> Unit) {
    val supported = item.lib != null && item.lib in supportedLibs
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ExtIcon(item.iconUrl)
        Spacer(Modifier.width(14.dp))
        val langs = item.languages.let { if (it.size > 3) stringResource(R.string.ext_lang_multi) else it.joinToString(" · ") }
        RowTexts(item.name, "${item.versionName} · $langs", if (item.nsfw) stringResource(R.string.ext_nsfw) else null, Modifier.weight(1f))
        when {
            busy -> Spinner()
            !supported -> Text(stringResource(R.string.ext_unsupported), color = SumikaColors.textSecondary, fontSize = 13.sp)
            else -> TextButton(onClick = onInstall) { Text(stringResource(R.string.ext_install), color = SumikaColors.accent, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    focusedBorderColor = SumikaColors.accent,
    unfocusedBorderColor = SumikaColors.textSecondary,
    cursorColor = SumikaColors.accent,
    focusedPlaceholderColor = SumikaColors.textSecondary,
    unfocusedPlaceholderColor = SumikaColors.textSecondary,
)

@Composable
private fun AddStoreDialog(onCancel: () -> Unit, onRead: (String) -> Unit) {
    var link by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.ext_repo_add), color = Color.White) },
        text = {
            Column {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(SumikaColors.cardSurface).padding(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(Icons.Outlined.WarningAmber, null, tint = SumikaColors.accent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.ext_repo_trust_warning), color = Color.White, fontSize = 13.sp)
                }
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.ext_repo_add_body), color = SumikaColors.textSecondary, fontSize = 14.sp)
                val uri = LocalUriHandler.current
                TextButton(
                    onClick = { runCatching { uri.openUri(REPO_GUIDE_URL) } },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                ) { Text(stringResource(R.string.ext_repo_where), color = SumikaColors.accent, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    singleLine = true,
                    placeholder = { Text("https://…/index.pb") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onRead(link) }, enabled = link.isNotBlank()) {
                Text(stringResource(R.string.ext_repo_read), color = SumikaColors.accent)
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.update_cancel), color = Color.White) } },
    )
}

@Composable
private fun Fingerprint(hex: String) = Text(
    hex.chunked(2).joinToString(":").uppercase(),
    color = Color.White,
    fontSize = 12.sp,
    fontFamily = FontFamily.Monospace,
)

@Composable
private fun ConfirmStoreDialog(store: Store, onCancel: () -> Unit, onAdd: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.ext_repo_confirm_title, store.name), color = Color.White) },
        text = {
            Column {
                Text(stringResource(R.string.ext_repo_confirm_body), color = SumikaColors.textSecondary, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                Text(store.indexUrl, color = Color.White, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Fingerprint(store.signingKey)
            }
        },
        confirmButton = { TextButton(onClick = onAdd) { Text(stringResource(R.string.ext_repo_confirm_yes), color = SumikaColors.accent) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.update_cancel), color = Color.White) } },
    )
}

@Composable
private fun TrustDialog(info: Extension.Info, onCancel: () -> Unit, onTrust: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.ext_trust_title, info.name), color = Color.White) },
        text = {
            Column {
                Text(stringResource(R.string.ext_trust_body), color = SumikaColors.textSecondary, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                Text(info.pkg, color = Color.White, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Fingerprint(info.signatures.last())
            }
        },
        confirmButton = { TextButton(onClick = onTrust) { Text(stringResource(R.string.ext_trust_yes), color = SumikaColors.accent) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.update_cancel), color = Color.White) } },
    )
}

@Composable
private fun problemTexts(): (Problem) -> String {
    val notExt = stringResource(R.string.ext_err_not_extension)
    val lib = stringResource(R.string.ext_err_lib)
    val unsigned = stringResource(R.string.ext_err_unsigned)
    val untrusted = stringResource(R.string.ext_err_untrusted)
    val downgrade = stringResource(R.string.ext_err_downgrade)
    val key = stringResource(R.string.ext_err_key)
    val malformed = stringResource(R.string.ext_err_malformed)
    val load = stringResource(R.string.ext_err_load)
    return { p ->
        when (p) {
            Problem.NotAnExtension -> notExt
            is Problem.UnsupportedLib -> lib.format(p.lib?.libLabel() ?: "?", p.supported.joinToString(", ") { it.libLabel() })
            Problem.Unsigned -> unsigned
            Problem.Untrusted -> untrusted
            Problem.Downgrade -> downgrade
            Problem.KeyChanged -> key
            Problem.Malformed -> malformed
            is Problem.LoadError -> load.format(p.message)
        }
    }
}

/** 1.6 stays 1.6, 14.0 becomes 14 (anime extensions count libs in whole numbers). */
private fun Double.libLabel(): String = if (this % 1.0 == 0.0) toLong().toString() else toString()
