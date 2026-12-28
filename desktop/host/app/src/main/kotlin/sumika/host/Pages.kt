package sumika.host

import android.os.Handler
import android.os.Looper
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.internal.MainDispatcherFactory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

/**
 * The pages of the extensions' WebViews. This process cannot start a browser: it asks the app, with lines like
 * {"browser":{"page":5,"op":"load","url":"..."}}, and is told what happens with {"id":0,"cmd":"browser","page":5,
 * "event":"finished",...} (browser.rs and pages.rs in the app).
 */
class Pages(
    private val agent: () -> String,
    private val say: (JsonObject) -> Unit,
    /** Told when the page of an extension stops at an "are you human?" check. */
    private val onCheck: (String, String) -> Unit,
) : sumika.Browser() {
    private class Page(val owner: String?, val to: Events) {
        val synced = ConcurrentHashMap<Long, CompletableFuture<Unit>>()
    }

    private class Trouble(val at: Long, val text: String, val check: Boolean)

    private val pages = ConcurrentHashMap<Long, Page>()
    private val troubles = ConcurrentHashMap<String, Trouble>()
    private val syncs = AtomicLong()
    // Not guessable: a number is all that is needed to give orders to a page.
    private val random = SecureRandom().apply { nextLong() }

    override fun agent(): String = agent.invoke().trim()

    override fun open(to: Events, how: Map<String, Any?>): Long {
        val owner = Caller.extension()
        val id = random.nextLong() and 0xFFFFFFFFFFFFF or 1
        pages[id] = Page(owner, to)
        val profile = MessageDigest.getInstance("SHA-256").digest(owner.orEmpty().toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        send(id, "open", how + ("profile" to profile))
        return id
    }

    override fun order(page: Long, op: String, what: Map<String, Any?>) {
        if (!mine(page)) return
        val more = if (op == "load" || op == "data") what + ("cookies" to cookies(what["url"].toString())) else what
        send(page, op, more)
        if (op == "close") pages.remove(page)?.synced?.values?.forEach { it.complete(Unit) }
    }

    private fun mine(page: Long): Boolean {
        val asks = Caller.extension()
        return pages[page]?.let { asks == null || asks == it.owner } ?: false
    }

    private fun send(page: Long, op: String, what: Map<String, Any?>) = say(buildJsonObject {
        put("browser", JsonObject(what.mapValues { json(it.value) } + mapOf("page" to JsonPrimitive(page), "op" to JsonPrimitive(op))))
    })

    /** The cookies the requests have for a site, as the browser wants them. */
    private fun cookies(address: String): List<Map<String, Any?>> {
        val url = address.toHttpUrlOrNull() ?: return emptyList()
        return SourceRuntime.network.cookieJar.ofSite(url).map { c ->
            buildMap {
                put("name", c.name)
                put("value", c.value)
                put("url", "${if (c.secure) "https" else url.scheme}://${c.domain}${c.path}")
                put("path", c.path)
                if (!c.hostOnly) put("domain", c.domain)
                if (c.persistent) put("expires", c.expiresAt / 1000)
                put("secure", c.secure)
                put("httpOnly", c.httpOnly)
            }
        }
    }

    override fun sync(page: Long) {
        val p = pages[page]?.takeIf { mine(page) } ?: return
        val n = syncs.incrementAndGet()
        val done = CompletableFuture<Unit>()
        p.synced[n] = done
        send(page, "cookies", mapOf("n" to n))
        runCatching { done.get(2, TimeUnit.SECONDS) }
        p.synced.remove(n)
    }

    override fun syncMine() {
        val mine = Caller.extension() ?: return
        pages.filterValues { it.owner == mine }.keys.forEach(::sync)
    }

    /** Called by the thread that reads from the app. */
    fun event(e: JsonObject) {
        val id = e["page"]?.jsonPrimitive?.longOrNull ?: return
        val p = pages[id] ?: return
        when (val event = e["event"]?.jsonPrimitive?.contentOrNull.orEmpty()) {
            "cookies" -> {
                keepCookies(e["cookies"] as? JsonArray)
                p.synced[e["n"]?.jsonPrimitive?.longOrNull]?.complete(Unit)
            }
            "check" -> {
                val own = e["agent"]?.jsonPrimitive?.contentOrNull.orEmpty().trim().let { if (it == agent()) "" else it }
                val text = "IOException: SITE_CHECK ${e["url"]?.jsonPrimitive?.contentOrNull} $own".trim()
                note(p.owner, text, check = true)
                if (e["stop"]?.jsonPrimitive?.booleanOrNull == true) {
                    p.owner?.let { onCheck(it, text) }
                    send(id, "close", emptyMap())
                    gone(id, p, "The site wants to check that you are human.")
                }
            }
            "gone" -> {
                val text = e["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                System.err.println("[page] ${p.owner}: $text")
                note(p.owner, "Exception: $text", check = false)
                gone(id, p, text)
            }
            else -> p.to.on(event, e.mapValues { plain(it.value) })
        }
    }

    private fun gone(id: Long, p: Page, text: String) {
        pages.remove(id)
        p.synced.values.forEach { it.complete(Unit) }
        p.to.on("gone", mapOf("text" to text))
    }

    private fun note(owner: String?, text: String, check: Boolean) {
        // A check says more than what comes soon after it.
        if (owner != null) troubles.merge(owner, Trouble(System.nanoTime(), text, check)) { old, new -> if (old.check && !new.check && new.at - old.at < 150_000_000_000) old else new }
    }

    /** Why a request made after [since] failed, if a page of its extension is to blame. */
    fun trouble(owner: String?, since: Long): String? = owner?.let(troubles::get)?.takeIf { it.at - since > 0 }?.text

    fun mainThreadAnswers(): Boolean {
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post(done::countDown)
        return done.await(5, TimeUnit.SECONDS)
    }
}

private fun json(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is Boolean -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Map<*, *> -> JsonObject(v.entries.associate { it.key.toString() to json(it.value) })
    is Collection<*> -> JsonArray(v.map(::json))
    else -> JsonPrimitive(v.toString())
}

private fun plain(e: JsonElement): Any? = when (e) {
    is JsonObject -> e.mapValues { plain(it.value) }
    is JsonArray -> e.map(::plain)
    is JsonNull -> null
    is JsonPrimitive -> if (e.isString) e.content else e.booleanOrNull ?: e.longOrNull ?: e.doubleOrNull
}

/** `Dispatchers.Main` for extensions: Android's main thread is the only one that may touch a WebView. */
@OptIn(InternalCoroutinesApi::class)
class MainThreadFactory : MainDispatcherFactory {
    override val loadPriority: Int get() = 0
    override fun createDispatcher(allFactories: List<MainDispatcherFactory>): MainCoroutineDispatcher = MainThread(false)
}

private class MainThread(private val now: Boolean) : MainCoroutineDispatcher() {
    private val handler = Handler(Looper.getMainLooper())
    override val immediate: MainCoroutineDispatcher = if (now) this else MainThread(true)
    override fun isDispatchNeeded(context: CoroutineContext) = !now || !Looper.getMainLooper().isCurrentThread
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        handler.post(block)
    }
}
