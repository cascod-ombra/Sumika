package io.github.cascodombra.sumika.ui.site

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.PageHeader
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlinx.coroutines.delay

/** True for a page of the site itself: not Cloudflare's own, whatever its language, nor a refusal or an error of the browser. */
private const val LET_IN = "location.protocol.startsWith('http') && typeof window._cf_chl_opt === 'undefined' && " +
    "!((performance.getEntriesByType('navigation')[0] || {}).responseStatus >= 400)"

/** The site itself, inside Sumika. The web view exists only while this page is open. */
@Composable
fun SiteScreen(visit: SiteVisit, onClose: (settled: Boolean) -> Unit) {
    val context = LocalContext.current
    var progress by remember { mutableIntStateOf(0) }
    var passed by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    val web = remember {
        runCatching {
            siteView(context, visit, onProgress = { progress = it }, onHistory = { canGoBack = it }, onPassed = { passed = true }, onGone = { onClose(false) })
        }.getOrNull()
    }
    val before = remember { if (visit.check) clearance(visit.url) else null }
    fun letIn(): Boolean = passed || clearance(visit.url).let { it != null && it != before }
    // Cookies can arrive a moment before the page moves on: a short pause lets it finish what it was doing.
    LaunchedEffect(passed) { if (passed) { delay(400); onClose(true) } }
    if (visit.check) LaunchedEffect(Unit) {
        while (!passed) {
            delay(500)
            if (letIn()) passed = true
        }
    }
    if (web != null) {
        DisposableEffect(web) { onDispose { web.stopLoading(); (web.parent as? ViewGroup)?.removeView(web); web.destroy() } }
        LifecycleResumeEffect(web) { web.onResume(); onPauseOrDispose { web.onPause() } }
    }
    // A check that was not passed is left as it was, one passed a moment ago counts. After a free visit the user may have signed in: try again.
    val leave = { onClose(!visit.check || letIn()) }
    BackHandler { if (canGoBack && !visit.check) web?.goBack() else leave() }

    Column(
        Modifier.fillMaxSize().background(SumikaColors.background).statusBarsPadding()
            .windowInsetsPadding(WindowInsets.displayCutout).navigationBarsPadding().imePadding(),
    ) {
        PageHeader(visit.host, stringResource(R.string.back), leave) {
            IconButton(onClick = { web?.reload() }) { Icon(SumikaIcons.Refresh, stringResource(R.string.ext_refresh), tint = SumikaColors.textPrimary) }
            if (!visit.check) IconButton(onClick = {
                val url = web?.url?.takeIf { it.startsWith("http") } ?: visit.url
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }) { Icon(SumikaIcons.OpenWeb, stringResource(R.string.site_external), tint = SumikaColors.textPrimary) }
        }
        if (visit.check) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (passed) SumikaIcons.CheckCircle else SumikaIcons.Shield, null, tint = SumikaColors.accent, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(if (passed) R.string.site_check_done else R.string.site_check_hint),
                color = SumikaColors.textSecondary, fontSize = 14.sp,
            )
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (web != null && progress < 100) LinearProgressIndicator(
                progress = { progress / 100f }, color = SumikaColors.accent, trackColor = SumikaColors.outline, modifier = Modifier.fillMaxWidth().height(2.dp),
            )
        }
        if (web != null) AndroidView(factory = { web }, modifier = Modifier.fillMaxSize().clipToBounds())
        else EmptyState(stringResource(R.string.site_no_view_title), stringResource(R.string.site_no_view_body), icon = SumikaIcons.Warning)
    }
}

private fun clearance(url: String): String? =
    CookieManager.getInstance().getCookie(url)?.split(";")?.map { it.trim() }?.firstOrNull { it.startsWith("cf_clearance=") }

/** True when [host] belongs to the same site as [home]: itself, one of its subdomains, or the domain above it. */
internal fun sameSite(host: String?, home: String): Boolean {
    if (host == null) return false
    val a = host.removePrefix("www.")
    val b = home.removePrefix("www.")
    return a == b || a.endsWith(".$b") || b.endsWith(".$a") && '.' in a
}

@SuppressLint("SetJavaScriptEnabled")
private fun siteView(
    context: android.content.Context,
    visit: SiteVisit,
    onProgress: (Int) -> Unit,
    onHistory: (Boolean) -> Unit,
    onPassed: () -> Unit,
    onGone: () -> Unit,
): WebView = WebView(context).apply {
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.useWideViewPort = true
    settings.loadWithOverviewMode = true
    settings.builtInZoomControls = true
    settings.displayZoomControls = false
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.userAgentString = visit.userAgent ?: SourceRuntime.network.defaultUserAgentProvider()
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) = onProgress(newProgress)
    }
    webViewClient = object : WebViewClient() {
        /** The page on screen was refused or did not load: finishing it does not mean being let in. */
        private var refused = false

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // Only web pages: links that open other apps, which adverts live on, lead nowhere.
            if (request.url.scheme != "https" && request.url.scheme != "http") return true
            // During a check the page has no reason to go elsewhere.
            return visit.check && request.isForMainFrame && !sameSite(request.url.host, visit.host)
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame && response.statusCode in setOf(403, 429, 503)) refused = true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            if (request.isForMainFrame) refused = true
        }

        /** Left alone, a page that crashes or takes too much memory would close the whole app. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onGone()
            return true
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) = onHistory(view.canGoBack())

        override fun onPageFinished(view: WebView, url: String?) {
            if (!visit.check) return
            if (refused) { refused = false; return }
            // Let in without a new cookie, for example because the address of the phone has changed since.
            view.evaluateJavascript(LET_IN) { if (it == "true") onPassed() }
        }
    }
    loadUrl(visit.url, visit.headers)
}
