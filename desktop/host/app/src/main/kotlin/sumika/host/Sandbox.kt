package sumika.host

import java.io.File
import java.io.FilePermission
import java.net.URL
import java.net.URLClassLoader
import java.security.Permission

/** Every extension gets its own loader, so the sandbox can tell extension code apart on the stack. */
class ExtensionClassLoader(urls: Array<URL>, parent: ClassLoader, val pkg: String) : URLClassLoader(urls, parent)

/**
 * Sandbox (JDK 17 SecurityManager). When extension code is anywhere on the call stack:
 * no starting programs, no writing or deleting files, no native libraries, no new class loaders,
 * no exiting the JVM, and reading files only in the host's own folders. Network is allowed.
 *
 * This is the second fence, and it keeps extensions apart from the host's own work. The first is
 * Windows' own: the whole process runs in an AppContainer (confine.rs in the app), which holds even if
 * this one is got around. The SecurityManager is gone in JDK 24+, but Sumika brings its own Java 17.
 */
class Sandbox(readable: List<File>) : SecurityManager() {
    private val readablePrefixes = readable.map { it.canonicalPath.lowercase().trimEnd('\\', '/') + File.separator }

    val denied = java.util.concurrent.CopyOnWriteArrayList<String>()

    override fun checkPermission(perm: Permission) {
        if (perm is RuntimePermission && perm.name == "setSecurityManager") throw SecurityException("sandbox: setSecurityManager")
        // Whoever asks: connections are often opened by the host's own threads for an extension.
        if (perm is java.net.SocketPermission && "connect" in perm.actions && atHome(perm.name)) {
            throw SecurityException("sandbox: the local network")
        }
        val ext = extensionOnStack(classContext) ?: return
        val pkg = (ext.classLoader as? ExtensionClassLoader)?.pkg ?: ext.name
        val reason = refuse(perm) ?: return
        val msg = "$pkg: $reason (${perm.javaClass.simpleName} ${perm.name} ${perm.actions})"
        denied += msg
        System.err.println("[sandbox] denied $msg")
        throw SecurityException("sandbox: $reason")
    }

    override fun checkPermission(perm: Permission, context: Any?) = checkPermission(perm)

    /**
     * The first extension class on the stack, walking from the most recent frame. Like Java's own
     * access check, a doPrivileged block stops the walk: what is below it does not count, unless the
     * code that called doPrivileged is itself extension code.
     */
    private fun extensionOnStack(stack: Array<Class<*>>): Class<*>? {
        // The sandbox's own work (looking up a path, writing the log) asks for permissions too: then
        // the sandbox is on the stack twice, with no extension in between. Seen from the stack and not
        // kept in a variable, which an extension could reach and change.
        val start = stack.indexOfFirst { it != Sandbox::class.java }.coerceAtLeast(0)
        for (i in start until stack.size) {
            val c = stack[i]
            if (c == Sandbox::class.java) return null
            if (isExtension(c)) return c
            if (c == java.security.AccessController::class.java) {
                // doPrivileged -> executePrivileged: skip every AccessController frame to reach the caller.
                var j = i + 1
                while (j < stack.size && stack[j] == java.security.AccessController::class.java) j++
                return stack.getOrNull(j)?.takeIf(::isExtension)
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

    private fun refuse(perm: Permission): String? = when (perm) {
        is FilePermission -> {
            val actions = perm.actions
            when {
                "execute" in actions -> "start a program"
                "write" in actions || "delete" in actions -> "write or delete a file"
                "read" in actions && !readableFile(perm.name) -> "read a file outside the host folders"
                else -> null
            }
        }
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

    private fun readableFile(name: String): Boolean {
        if (name == "<<ALL FILES>>") return false
        val path = runCatching { File(name).canonicalPath.lowercase() }.getOrElse { return false }
        return readablePrefixes.any { path.startsWith(it) || path + File.separator == it }
    }

    private companion object {
        val MESSENGERS = listOf(
            "sumika.Native", "app.cash.quickjs.QuickJs", "java.beans.EventHandler", "java.lang.invoke.MethodHandleProxies",
        )
    }
}
