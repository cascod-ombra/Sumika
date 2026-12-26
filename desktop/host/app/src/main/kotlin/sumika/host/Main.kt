package sumika.host

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.Response
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Only the checks of the sandbox start Java with this. */
private val SELF_TEST = java.lang.Boolean.getBoolean("sumika.selftest")

/**
 * Sumika extension host. One JSON request per line on stdin, one JSON answer per line on stdout:
 *   {"id":1,"cmd":"load","path":"..."} -> {"id":1,"ok":true,"result":{...}}
 * Requests run in parallel, so answers can come in any order; {"cmd":"cancel","target":1} stops one.
 * stdout carries only answers; everything else (extension logs included) goes to stderr.
 * The host ends by itself when stdin closes, so it never outlives the app.
 */
fun main(args: Array<String>) {
    val out = PrintStream(FileOutputStream(FileDescriptor.out), false, "UTF-8")
    System.setOut(System.err)

    val opts = args.toList().windowed(2, 2, partialWindows = true).associate { it[0] to it.getOrNull(1) }
    val dataDir = File(opts["--data"] ?: error("--data <folder> is required")).apply { mkdirs() }
    val extDir = File(opts["--extensions"] ?: error("--extensions <folder> is required"))

    fun answer(json: JsonObject) = synchronized(out) {
        out.println(json)
        out.flush()
    }

    Sandbox.Disk.tidy(dataDir)
    val running = ConcurrentHashMap<Long, Request>()
    // A page that only asks for a check will give nothing else: who waits for it is told now, not after a timeout.
    val pages = Pages({ browserName }, ::answer) { pkg, check ->
        running.forEach { (id, r) ->
            if (r.pkg == pkg && running.remove(id, r)) {
                answer(buildJsonObject { put("id", id); put("ok", false); put("error", check) })
                r.job.cancel()
            }
        }
    }
    sumika.Browser.attach(pages)
    val context = DesktopContext(dataDir)
    SourceRuntime.init(DesktopApplication(context), versionCode = 9, versionName = "0.09-desktop") { browserName }
    javax.imageio.ImageIO.setUseCache(false)

    // Host libraries set up their singletons lazily (logging, OkHttp's platform, TLS). Do it now,
    // before the sandbox, so it never happens with extension code on the stack and gets refused.
    java.util.logging.LogManager.getLogManager()
    SourceRuntime.network.client.connectionPool
    javax.net.ssl.SSLContext.getDefault()
    java.net.InetAddress.getLoopbackAddress()
    kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Main) {}
    Caller.extension()
    // zstd (used by okhttp-zstd) unpacks and loads its DLL on first use.
    (Class.forName("com.squareup.zstd.Zstd").getMethod("zstdDecompressor").invoke(null) as AutoCloseable).close()

    // Behind the sandbox nobody can start this class. In the test it is there, so that what comes after it is tried too.
    if (SELF_TEST) Class.forName("sun.reflect.misc.MethodUtil")

    // What the app says is for this function only: an extension that read it too would take it away.
    val input = System.`in`
    System.setIn(java.io.InputStream.nullInputStream())

    val libDir = File(Host::class.java.protectionDomain.codeSource.location.toURI()).parentFile
    System.setSecurityManager(Sandbox(listOf(File(System.getProperty("java.home")), libDir, extDir, dataDir), dataDir))

    val locals = LocalServers(::answer)
    val host = Host(ExtensionLoader(File(dataDir, "dex2jar").apply { mkdirs() }), locals)

    // Large stacks: Java's regex engine recurses where Android's (ICU) does not, and some extensions'
    // patterns overflow the default 1 MB on long pages. Only the part really used takes memory.
    val pool = ThreadPoolExecutor(WORKERS, WORKERS, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(null, r, "request", STACK_BYTES).apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    answer(buildJsonObject { put("id", 0); put("ok", true); put("result", "ready") })

    val reader = input.bufferedReader(Charsets.UTF_8)
    while (true) {
        val line = reader.readLine() ?: break
        if (line.isBlank()) continue
        val req = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
        val id = req["id"]?.jsonPrimitive?.long ?: continue
        val cmd = req["cmd"]?.jsonPrimitive?.content.orEmpty()
        if (cmd == "quit") break
        if (cmd == "session") {
            // Here and not in the pool: the requests after it must find it in place.
            runCatching { useSession(req) }.onFailure { it.printStackTrace(System.err) }
            continue
        }
        if (cmd == "browser") {
            // Here too: extensions wait for some of these.
            runCatching { pages.event(req) }.onFailure { it.printStackTrace(System.err) }
            continue
        }
        if (cmd == "line") {
            // Here too: they are many and quick, and the pool is for what takes time.
            runCatching { locals.event(req) }.onFailure { it.printStackTrace(System.err) }
            continue
        }
        if (cmd == "cancel") {
            running[req["target"]?.jsonPrimitive?.long]?.job?.cancel()
            continue
        }
        // Registered before it waits in the queue, so a cancelled request never starts.
        val job = Job()
        val request = Request(job, host.owner(req))
        running[id] = request
        pool.execute {
            val start = System.nanoTime()
            val reply = try {
                val result = runBlocking(job) { withTimeout(TIMEOUT_MS) { host.handle(cmd, req) } }
                buildJsonObject { put("id", id); put("ok", true); put("result", result) }
            } catch (e: Throwable) {
                buildJsonObject { put("id", id); put("ok", false); put("error", pages.trouble(request.pkg, start).takeIf { !job.isCancelled } ?: describe(e, job)) }
            }
            if (running.remove(id, request)) answer(reply)
            if (System.nanoTime() - start > TIMEOUT_MS * 900_000 && !pages.mainThreadAnswers()) {
                // An extension holds the thread every page needs: the app starts a new host at the next request.
                System.err.println("[host] the main thread is stuck")
                Runtime.getRuntime().halt(4)
            }
        }
    }
    exitProcess(0)
}

private class Request(val job: Job, val pkg: String?)

/** The browser name extensions use unless they have their own; after a check, that of its window. */
@Volatile
private var browserName =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

private fun useSession(req: JsonObject) {
    req["agent"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { browserName = it }
    keepCookies(req["cookies"] as? JsonArray)
}

/** Cookies of a browser among those of the requests. Those that last as long as the browser are kept a day. */
internal fun keepCookies(all: JsonArray?) {
    for (c in all.orEmpty()) runCatching {
        fun text(k: String) = c.jsonObject[k]?.jsonPrimitive?.contentOrNull.orEmpty()
        val domain = text("domain")
        val expires = text("expires").toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 1000).toLong() } ?: (System.currentTimeMillis() + 86_400_000)
        val cookie = Cookie.Builder().name(text("name")).value(text("value")).path(text("path").ifEmpty { "/" }).expiresAt(expires)
        if (domain.startsWith(".")) cookie.domain(domain.drop(1)) else cookie.hostOnlyDomain(domain)
        if (text("secure") == "true") cookie.secure()
        if (text("httpOnly") == "true") cookie.httpOnly()
        val url = HttpUrl.Builder().scheme("https").host(domain.removePrefix(".")).build()
        SourceRuntime.network.cookieJar.saveFromResponse(url, listOf(cookie.build()))
    }.onFailure { System.err.println("[host] cookie left out: ${it.javaClass.simpleName}") }
}

private const val WORKERS = 6
private const val STACK_BYTES = 256L * 1024 * 1024
private const val TIMEOUT_MS = 120_000L

private fun describe(e: Throwable, job: Job): String {
    if (job.isCancelled && e is CancellationException) return "CANCELLED"
    // Bounded: an extension could build a chain of causes that loops.
    val root = generateSequence(e) { it.cause }.take(20).last()
    System.err.println("[host] request failed:")
    e.printStackTrace(System.err)
    return "${root.javaClass.simpleName}: ${root.message.orEmpty()}"
}

internal class Host(private val loader: ExtensionLoader, private val locals: LocalServers) {
    private val settings = Settings()
    private val desk = AnimeDesk()
    private val sources = ConcurrentHashMap<Long, Shop>()
    private val loaded = ConcurrentHashMap<String, LoadedExtension>()

    /** Pages of the last chapters opened: some extensions return their own Page classes. */
    private val pageCache = object : LinkedHashMap<String, List<Page>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Page>>) = size > 6
    }

    suspend fun handle(cmd: String, r: JsonObject): JsonElement = when (cmd) {
        "load" -> load(r)
        "unload" -> unload(r.str("pkg"))
        "popular" -> r.int("page", 1).let { p ->
            shop(r).open({ listing(it.getPopularManga(p)) }, { listing(it.getPopularAnime(p)) })
        }
        "latest" -> r.int("page", 1).let { p ->
            shop(r).open({ listing(it.getLatestUpdates(p)) }, { listing(it.getLatestUpdates(p)) })
        }
        "search" -> r.int("page", 1).let { p ->
            shop(r).open(
                { listing(it.getSearchManga(p, r.str("query"), chosen(it.getFilterList(), r))) },
                { listing(it.getSearchAnime(p, r.str("query"), chosen(it.getFilterList(), r))) },
            )
        }
        "filters" -> shop(r).filters()
        "manga" -> shop(r).open({ manga(it, r) }, { desk.title(it, r.anime()) })
        "servers" -> desk.servers(anime(r), r.episode())
        "videos" -> desk.videos(anime(r), r.str("chapter"), r.int("server", 0))
        "local" -> JsonNull.also { locals.start(anime(r) as? AnimeHttpSource ?: error("not an online source"), r.int("port", 0)) }
        "pages" -> pages(r)
        "image" -> image(r)
        "fetch" -> fetch(r)
        "settings" -> settings.show(shop(r))
        "setting" -> settings.change(shop(r), r.int("index", -1), r.str("what"), r["value"] ?: JsonNull)
        "selftest" -> if (SELF_TEST) selftest(File(r.str("jar"))) else error("not a test")
        else -> error("unknown command $cmd")
    }

    /** The extension a request is for. */
    fun owner(r: JsonObject): String? {
        val source = r.opt("source")?.toLongOrNull()
        return loaded.values.firstOrNull { e -> e.sources.any { it.id == source } }?.manifest?.pkg ?: r.opt("pkg")
    }

    private fun shop(r: JsonObject): Shop = sources[r.str("source").toLong()] ?: error("NO_SOURCE ${r.str("source")}")
    private fun source(r: JsonObject): Source = shop(r).manga ?: error("not a manga source")
    private fun anime(r: JsonObject): AnimeSource = shop(r).anime ?: error("not an anime source")

    private inline fun <T> Shop.open(manga: (Source) -> T, anime: (AnimeSource) -> T): T =
        this.manga?.let(manga) ?: anime(this.anime!!)

    private fun load(r: JsonObject): JsonElement {
        val ext = loader.load(File(r.str("path")), r.str("pkg"), r.str("key"))
        // An extension must not take over the sources of another one.
        ext.sources.forEach { s ->
            val owner = loaded.values.firstOrNull { it.manifest.pkg != ext.manifest.pkg && it.sources.any { o -> o.id == s.id } }
            check(owner == null) { "source ${s.name} already belongs to ${owner?.manifest?.pkg}" }
        }
        unload(ext.manifest.pkg)
        loaded[ext.manifest.pkg] = ext
        ext.sources.forEach { sources[it.id] = it }
        return buildJsonObject {
            put("pkg", ext.manifest.pkg)
            put("version", ext.manifest.versionName)
            put("anime", ext.sources.any { it.anime != null })
            put("versionCode", ext.manifest.versionCode.toLong())
            put("sources", buildJsonArray {
                ext.sources.forEach { s ->
                    add(buildJsonObject {
                        put("id", s.id.toString())
                        put("name", s.name)
                        put("lang", s.lang)
                        put("latest", s.latest)
                        put("settings", s.hasSettings)
                        put("baseUrl", s.baseUrl)
                    })
                }
            })
        }
    }

    private fun unload(pkg: String): JsonElement {
        loaded.remove(pkg)?.let { old ->
            old.sources.forEach {
                sources.remove(it.id)
                settings.forget(it.id)
                locals.stop(it.id)
            }
            synchronized(pageCache) { pageCache.clear() }
            desk.forget()
            old.loader.close() // frees the file, so Windows lets the app replace or delete it
        }
        return JsonNull
    }

    private fun listing(page: MangasPage) = listing(page.mangas.map { it.toJson() }, page.hasNextPage)
    private fun listing(page: AnimesPage) = listing(page.animes.map { it.toJson() }, page.hasNextPage)
    private fun listing(items: List<JsonObject>, hasNext: Boolean): JsonElement = buildJsonObject {
        put("hasNext", hasNext)
        put("items", JsonArray(items))
    }

    private suspend fun manga(source: Source, r: JsonObject): JsonElement {
        val given = r.manga()
        val update = source.getMangaUpdate(given, emptyList(), fetchDetails = true, fetchChapters = true)
        val details = update.manga()
        val chapters = update.chapters()
        (source as? HttpSource)?.let { s -> chapters.forEach { c -> runCatching { s.prepareNewChapter(c, details) } } }
        return buildJsonObject {
            put("manga", details.toJson(fallback = given))
            put("webUrl", runCatching { (source as? HttpSource)?.getMangaUrl(given) }.getOrNull())
            put("chapters", buildJsonArray {
                chapters.forEach { c ->
                    add(buildJsonObject {
                        put("url", c.url)
                        put("name", c.name)
                        put("number", c.chapter_number)
                        put("scanlator", c.scanlator)
                        put("date", c.date_upload)
                        put("memo", c.memo)
                    })
                }
            })
        }
    }

    private suspend fun pages(r: JsonObject): JsonElement {
        val source = source(r)
        val chapter = SChapter.create().apply {
            url = r.str("chapter")
            name = r.opt("name").orEmpty()
            (r["memo"] as? JsonObject)?.let { memo = it }
        }
        val pages = source.getPageList(chapter)
        synchronized(pageCache) { pageCache["${source.id}|${chapter.url}"] = pages }
        return JsonArray(pages.map { p -> buildJsonObject { put("url", p.url); put("imageUrl", p.imageUrl) } })
    }

    /** Downloads one page the way the reader does and leaves it where the app asked. */
    private suspend fun image(r: JsonObject): JsonElement {
        val source = source(r) as? HttpSource ?: error("not an online source")
        val index = r.int("index", 0)
        val page = synchronized(pageCache) { pageCache["${source.id}|${r.str("chapter")}"] }?.getOrNull(index)
            ?: Page(index, r.opt("url").orEmpty(), r.opt("imageUrl"))
        if (page.imageUrl.isNullOrBlank()) page.imageUrl = source.getImageUrl(page)
        return source.getImage(page).use { save(it, File(r.str("out")), MAX_PAGE_BYTES) }
    }

    /** Downloads a cover with the headers and the client of its source. */
    private suspend fun fetch(r: JsonObject): JsonElement {
        val (client, headers) = shop(r).web ?: error("not an online source")
        return client.newCall(GET(r.str("url"), headers)).await()
            .use { save(it, File(r.str("out")), MAX_COVER_BYTES) }
    }

    /** Written beside and then renamed: a file with the final name is always complete. */
    private fun save(response: Response, out: File, maxBytes: Long): JsonElement {
        check(response.isSuccessful) { "HTTP ${response.code}" }
        out.parentFile?.mkdirs()
        // The app gives every request a name of its own. (createTempFile asks for the disk's details, which
        // Windows refuses to a container.)
        val part = File(out.path + ".part")
        try {
            var total = 0L
            part.outputStream().use { file ->
                val input = response.body.byteStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    check(total <= maxBytes) { "the image is too large" }
                    file.write(buffer, 0, n)
                }
            }
            check(total > 0) { "the site sent an empty image" }
            java.nio.file.Files.move(part.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            return buildJsonObject { put("bytes", total) }
        } finally {
            part.delete()
        }
    }

    /** Loads a deliberately hostile test class in an extension loader and reports what the sandbox let through. */
    private fun selftest(jar: File): JsonElement {
        val l = ExtensionClassLoader(arrayOf(jar.toURI().toURL()), javaClass.classLoader, "selftest.evil")
        @Suppress("UNCHECKED_CAST")
        val probe = l.loadClass("evil.Evil").getDeclaredConstructor().newInstance() as java.util.function.Supplier<List<String>>
        return JsonArray(probe.get().map { JsonPrimitive(it) })
    }

    private companion object {
        const val MAX_PAGE_BYTES = 100L * 1024 * 1024
        const val MAX_COVER_BYTES = 20L * 1024 * 1024
    }
}

private fun SManga.toJson(fallback: SManga? = null): JsonObject = buildJsonObject {
    // Extensions may leave url and title unset (lateinit) in the details: keep what we had.
    put("url", runCatching { url }.getOrNull()?.ifBlank { null } ?: fallback?.url.orEmpty())
    put("title", runCatching { title }.getOrNull()?.ifBlank { null } ?: fallback?.title.orEmpty())
    put("thumbnail", thumbnail_url ?: fallback?.thumbnail_url)
    put("author", author)
    put("artist", artist)
    put("description", description)
    put("genres", JsonArray(genres.map { JsonPrimitive(it) }))
    put("status", status)
    put("memo", memo)
}

private fun JsonObject.manga(): SManga = SManga.create().also {
    it.url = str("url")
    it.title = opt("title").orEmpty()
    it.thumbnail_url = opt("thumbnail")
    (this["memo"] as? JsonObject)?.let { m -> it.memo = m }
}

private fun JsonObject.anime(): SAnime = SAnime.create().also {
    it.url = str("url")
    it.title = opt("title").orEmpty()
    it.thumbnail_url = opt("thumbnail")
    (this["memo"] as? JsonObject)?.let { m -> it.memo = m }
}

private fun JsonObject.episode(): SEpisode = SEpisode.create().also {
    it.url = str("chapter")
    it.name = opt("name").orEmpty()
    opt("number")?.toFloatOrNull()?.let { n -> it.episode_number = n }
    it.scanlator = opt("scanlator")
    (this["memo"] as? JsonObject)?.let { m -> it.memo = m }
}

private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull ?: error("missing $k")
private fun JsonObject.opt(k: String) = this[k]?.jsonPrimitive?.contentOrNull
private fun JsonObject.int(k: String, def: Int) = this[k]?.jsonPrimitive?.int ?: def
