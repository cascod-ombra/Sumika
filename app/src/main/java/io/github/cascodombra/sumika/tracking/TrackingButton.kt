package io.github.cascodombra.sumika.tracking

import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.components.GlassSheet
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.Track
import io.github.cascodombra.sumika.designsystem.components.*
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackingButton(id: Long, kind: String, title: String) {
    var open by remember(id) { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(SumikaIcons.Tracking, "Tracking", tint = SumikaColors.textPrimary)
    }
    if (!open) return
    val app = LocalContext.current.applicationContext as SumikaApplication
    val accounts = app.tracking
    val connected by accounts.connected.collectAsState()
    val dao = app.library.db.tracks()
    val links by remember(id, kind) { dao.observe(id, kind) }.collectAsState(emptyList())
    GlassSheet(onDismissRequest = { open = false }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().imePadding()) {
            Text("Tracking", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            if (connected.isEmpty()) Text("Connect an account under Settings > Tracking to link this series.")
            else {
                var service by remember(connected) { mutableStateOf(connected.first()) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    connected.forEach { PillChip(it.label, service == it) { service = it } }
                }
                key(service) {
                    var query by remember { mutableStateOf(title) }
                    var attempt by remember { mutableIntStateOf(0) }
                    var owner by remember { mutableStateOf<Long?>(null) }
                    val linked = links.find { it.service == service && it.owner == owner }
                    val scope = rememberCoroutineScope()
                    var results by remember { mutableStateOf(emptyList<Track>()) }
                    var message by remember { mutableStateOf("") }
                    LaunchedEffect(attempt, linked) {
                        if (linked != null) return@LaunchedEffect
                        val term = query.trim()
                        results = emptyList()
                        message = "Searching..."
                        try {
                            val api = TrackingApi(accounts, service)
                            val account = withContext(Dispatchers.IO) { api.owner() }
                            owner = account
                            if (links.none { it.owner == account && it.service == service } && term.isNotBlank()) {
                                results = withContext(Dispatchers.IO) { api.search(id, kind, account, term) }
                            }
                            message = if (results.isEmpty()) "No results. Try another title." else "Select a title to link"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: RateLimited) {
                            message = "Try again in ${e.seconds} seconds."
                        } catch (_: LoginRequired) {
                            message = "Please log in again."
                        } catch (_: Exception) {
                            message = "Search failed. Check your connection and try again."
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (linked != null) {
                        Text(linked.title, style = MaterialTheme.typography.titleMedium)
                        // The account knows the real progress: not to be shown in incognito.
                        if (!io.github.cascodombra.sumika.data.Incognito.on) Text("Progress: ${linked.progress} / ${linked.total.takeIf { it > 0 } ?: "?"}")
                        TextButton(onClick = { scope.launch { dao.unlink(linked) } }) { Text("Unlink") }
                    } else {
                        SearchField(query, { query = it }, "Series title", { attempt++ }, onClear = { query = "" })
                        TextButton(onClick = { attempt++ }, enabled = query.isNotBlank()) { Text("Search") }
                        Text(message)
                        LazyColumn(Modifier.weight(1f, fill = false)) {
                            items(results) { result ->
                                NavigationRow(SumikaIcons.Tracking, result.title, "${service.label} #${result.remoteId}") {
                                    scope.launch { dao.link(result); TrackPull.linked(app, result) }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
