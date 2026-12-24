package sumika.host

import java.io.File
import java.io.FilePermission
import java.net.URL
import java.net.URLClassLoader
import java.security.Permission

/** Every extension gets its own loader, so the sandbox can tell extension code apart on the stack. */
class ExtensionClassLoader(urls: Array<URL>, parent: ClassLoader, val pkg: String) : URLClassLoader(urls, parent) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        if (Sandbox.hidden(name.substringBeforeLast('.', ""))) throw ClassNotFoundException(name)
        return super.loadClass(name, resolve)
    }
}

/**
 * Sandbox (JDK 17 SecurityManager). When extension code is anywhere on the call stack:
 * no starting programs, no writing or deleting files outside two folders of its own, no native libraries,
 * no new class loaders, no exiting the JVM, no looking into the host's classes, and reading files only in the
 * host's own folders. Network is allowed.
 *
 * This is the second fence, and it keeps extensions apart from the host's own work. The first is
 * Windows' own: the whole process runs in an AppContainer (confine.rs in the app), which holds even if
 * this one is got around. The SecurityManager is gone in JDK 24+, but Sumika brings its own Java 17.
 */
class Sandbox(readable: List<File>, private val dataDir: File) : SecurityManager() {
    private val readablePrefixes = readable.map { it.canonicalPath.lowercase().trimEnd('\\', '/') + File.separator }

    private val inside = dataDir.canonicalPath.lowercase() + File.separator

    val denied = java.util.concurrent.CopyOnWriteArrayList<String>()

    override fun checkPermission(perm: Permission) {
        if (perm is RuntimePermission && perm.name == "setSecurityManager") throw SecurityException("sandbox: setSecurityManager")
        // Whoever asks: connections are often opened by the host's own threads for an extension.
        if (perm is java.net.SocketPermission && "connect" in perm.actions && atHome(perm.name)) {
            throw SecurityException("sandbox: the local network")
        }
        val ext = extensionOnStack(classContext, grave(perm)) ?: return
        val pkg = (ext.classLoader as? ExtensionClassLoader)?.pkg ?: ext.name
        val reason = refuse(perm, pkg) ?: return
        val msg = "$pkg: $reason (${perm.javaClass.simpleName} ${perm.name} ${perm.actions})"
        denied += msg
        System.err.println("[sandbox] denied $msg")
        throw SecurityException("sandbox: $reason")
    }

    override fun checkPermission(perm: Permission, context: Any?) = checkPermission(perm)

    /** Java asks this before showing the members of a class of another loader. */
    override fun checkPackageAccess(pkg: String) {
        super.checkPackageAccess(pkg)
        if (!hidden(pkg)) return
        val stack = classContext.dropWhile { it == Sandbox::class.java }
        val asks = stack.indexOfFirst { isExtension(it) || (it.classLoader != null && it.classLoader != ClassLoader.getPlatformClassLoader()) }
        // Java also loads classes by itself while an extension works: then nothing of reflection is in between.
        val reflection = stack.take(asks.coerceAtLeast(0)).any { it == Class::class.java || it.packageName in REFLECTION }
        if (asks >= 0 && reflection && isExtension(stack[asks])) throw SecurityException("sandbox: the host's own classes")
    }

    /**
     * The first extension class on the stack, walking from the most recent frame. Like Java's own
     * access check, a doPrivileged block stops the walk: what is below it does not count, unless the
     * code that called doPrivileged is itself extension code.
     *
     * Not so for what is [grave]. Java itself keeps to who first asked there, by a context it saved before and
     * this sandbox does not see: many of its classes do on their own authority what they are told (class
     * loaders, java.beans, XSLT). So the walk goes on, except for the few that decide by themselves.
     */
    private fun extensionOnStack(stack: Array<Class<*>>, grave: Boolean): Class<*>? {
        // The sandbox's own work (looking up a path, writing the log) asks for permissions too: then
        // the sandbox is on the stack twice, with no extension in between. Seen from the stack and not
        // kept in a variable, which an extension could reach and change.
        val start = stack.indexOfFirst { it != Sandbox::class.java }.coerceAtLeast(0)
        var i = start
        while (i < stack.size) {
            val c = stack[i++]
            if (c == Sandbox::class.java) return null
            if (isExtension(c)) return c
            if (c == java.security.AccessController::class.java) {
                // doPrivileged -> executePrivileged: skip every AccessController frame to reach the caller.
                while (i < stack.size && stack[i] == java.security.AccessController::class.java) i++
                val asks = stack.getOrNull(i) ?: return null
                if (isExtension(asks)) return asks
                if (!grave || OWN_AUTHORITY.any { asks.name == it || asks.name.startsWith("$it\$") }) return null
            }
        }
        return null
    }

    /**
     * Extension code, or a class that calls whatever it was told to: given to a new thread, it would
     * otherwise do for an extension what the extension cannot do, with nothing of it on the stack.
     */
    private fun isExtension(c: Class<*>): Boolean =
        c.classLoader is ExtensionClassLoader || MESSENGERS.any { c.name == it || c.name.startsWith("$it\$") }

    /** What would let an extension out of the sandbox, or change something. */
    private fun grave(perm: Permission): Boolean = when (perm) {
        is FilePermission -> "read" != perm.actions
        is java.nio.file.LinkPermission -> true
        is RuntimePermission -> perm.name.startsWith("loadLibrary.") || perm.name.startsWith("exitVM") || perm.name in GRAVE
        else -> false
    }

    private fun refuse(perm: Permission, pkg: String): String? = when (perm) {
        is FilePermission -> {
            val actions = perm.actions
            when {
                "execute" in actions -> "start a program"
                "write" in actions || "delete" in actions ->
                    if (ownFile(perm.name, pkg)) null.also { Disk.watch(dataDir) } else "write or delete a file"
                "read" in actions && !readableFile(perm.name, pkg) -> "read a file outside the host folders"
                else -> null
            }
        }
        // A file with two names, or one that leads to another.
        is java.nio.file.LinkPermission -> "make a link"
        is RuntimePermission -> when {
            // The JDK loads some of its own DLLs lazily (extnet for sockets); only those are allowed.
            perm.name.startsWith("loadLibrary.") && !jdkLibrary(perm.name.removePrefix("loadLibrary.")) -> "load a native library"
            perm.name.startsWith("exitVM") -> "exit the JVM"
            perm.name in setOf("createClassLoader", "setIO", "shutdownHooks", "manageProcess", "createSecurityManager", "setFactory",
                // The channel to the app: it could answer in the name of other extensions.
                "writeFileDescriptor", "readFileDescriptor") ->
                "runtime permission ${perm.name}"
            else -> null
        }
        else -> null
    }

    /** Addresses of the devices on the same network: routers, printers, other computers. */
    private fun atHome(target: String): Boolean {
        val host = target.substringBeforeLast(':').removeSurrounding("[", "]")
        // Java asks again with the address once a name is resolved.
        if (host.isEmpty() || !host.all { it.isDigit() || it in ".:%abcdefABCDEF" } || host.none { it in ".:" }) return false
        val a = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return false
        val b = a.address
        val uniqueLocal = b.size == 16 && (b[0].toInt() and 0xfe) == 0xfc
        val carrier = b.size == 4 && b[0].toInt() == 100 && (b[1].toInt() and 0xc0) == 64
        return a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress || uniqueLocal || carrier
    }

    private val jdkBin = File(System.getProperty("java.home"), "bin")

    private fun jdkLibrary(name: String): Boolean =
        name.matches(Regex("[A-Za-z0-9_]+")) && File(jdkBin, "$name.dll").isFile

    private fun ownFile(name: String, pkg: String): Boolean {
        if (name == "<<ALL FILES>>") return false
        val path = runCatching { File(name).canonicalPath.lowercase() }.getOrElse { return false }
        // "file:more" is a second content of a file, which its length does not show.
        if (':' in path.drop(2)) return false
        return KINDS.any { kind -> inside(path, ownFolder(dataDir, kind, pkg)) }
    }

    private fun inside(path: String, folder: File): Boolean {
        val f = folder.canonicalPath.lowercase()
        return path == f || path.startsWith(f + File.separator)
    }

    private fun readableFile(name: String, pkg: String): Boolean {
        if (name == "<<ALL FILES>>") return false
        val path = runCatching { File(name).canonicalPath.lowercase() }.getOrElse { return false }
        // What other extensions keep is theirs.
        val kind = KINDS.firstOrNull { path.startsWith(inside + it + File.separator) }
        if (kind != null) return inside(path, ownFolder(dataDir, kind, pkg))
        return readablePrefixes.any { path.startsWith(it) || path + File.separator == it }
    }

    /** Extensions must not fill the disk: what they keep is measured while the host works. */
    object Disk {
        private const val MOST = 1L shl 30
        private const val KEPT = 256L shl 20
        private val watching = java.util.concurrent.atomic.AtomicBoolean()

        private fun files(dir: File) = dir.walk().filter { it.isFile }

        /** An empty file takes room too. */
        private fun room(f: File) = maxOf(f.length(), 4096)

        /** At the start: the oldest files of the caches go, and too large a folder of files too. */
        fun tidy(dataDir: File) {
            val all = files(File(dataDir, "cache")).sortedByDescending { it.lastModified() }.toList()
            var total = 0L
            all.forEach { f -> total += room(f); if (total > KEPT) f.delete() }
            File(dataDir, "files").listFiles()?.filter { d -> files(d).sumOf(::room) > KEPT }?.forEach { it.deleteRecursively() }
        }

        /** Called when an extension writes. */
        fun watch(dataDir: File) {
            if (!watching.compareAndSet(false, true)) return
            Thread({
                while (true) {
                    Thread.sleep(2000)
                    if (KINDS.sumOf { k -> files(File(dataDir, k)).sumOf(::room) } > MOST) {
                        System.err.println("[host] extensions wrote too much")
                        Runtime.getRuntime().halt(3)
                    }
                }
            }, "disk").apply { isDaemon = true }.start()
        }
    }

    companion object {
        private val KINDS = listOf("cache", "files")
        private val REFLECTION = setOf("java.lang.reflect", "java.lang.invoke", "jdk.internal.reflect", "sun.reflect.misc")
        private val GRAVE = setOf("createClassLoader", "setIO", "manageProcess", "createSecurityManager", "writeFileDescriptor", "readFileDescriptor")

        /** They call what they were told to, not what they choose. */
        private val MESSENGERS = listOf(
            "sumika.Native", "app.cash.quickjs.QuickJs", "android.webkit.WebView",
            "java.lang.invoke.MethodHandleProxies", "java.beans.EventHandler", "java.beans.Statement", "java.beans.Expression",
            "javax.swing.UIDefaults", "sun.reflect.misc.MethodUtil", "sun.reflect.misc.Trampoline",
        )

        /** They ask for something grave for themselves, whoever is using them: the loader of the only library
         *  extensions need, Java's own faster reflection, and its texts in other languages. */
        private val OWN_AUTHORITY = listOf("sumika.NativeFile", "jdk.internal.reflect.ClassDefiner", "java.util.ResourceBundle")

        /**
         * Packages that are not for extensions: the host's own classes, among which is the way to the app, and
         * what writes in the memory without asking anybody.
         */
        fun hidden(pkg: String) = pkg == "sumika" || pkg.startsWith("sumika.") || pkg == "sun.misc"
    }
}
