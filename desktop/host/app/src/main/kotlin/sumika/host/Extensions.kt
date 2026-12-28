package sumika.host

import com.android.apksig.ApkVerifier
import com.googlecode.d2j.dex.Dex2jar
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.security.MessageDigest
import java.util.jar.JarFile
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Where the manifest names the classes: of a manga extension, or of an anime one. */
private val CLASS_KEYS = listOf("tachiyomi.extension.class", "tachiyomi.animeextension.class")

class LoadedExtension(
    val manifest: Manifest,
    val signer: String,
    val sources: List<Shop>,
    val loader: ExtensionClassLoader,
)

/**
 * Loads an extension on the JVM: checks the signature against the key of the repository it
 * comes from, turns the APK's Dalvik code into a JAR with dex2jar (cached), then creates its sources.
 */
class ExtensionLoader(private val cacheDir: File) {

    /** [pkg] and [key] are what the repository promised: anything else is refused. */
    fun load(file: File, pkg: String, key: String): LoadedExtension {
        val manifest = ZipFile(file).use { z ->
            val entry = z.getEntry("AndroidManifest.xml") ?: error("no AndroidManifest.xml")
            Axml.parse(z.getInputStream(entry).readBytes())
        }
        check(CLASS_KEYS.any { it in manifest.meta }) { "${file.name}: not a manga or anime extension" }
        check(manifest.pkg == pkg) { "${file.name}: contains ${manifest.pkg}, expected $pkg" }

        val signer = signerOf(file)
        check(signer == key.lowercase()) { "UNTRUSTED_KEY ${file.name} is signed with $signer" }

        val urls = if (file.extension.equals("apk", true)) {
            val jar = File(cacheDir, "${manifest.pkg}-${manifest.versionCode}-${sha256(file.readBytes()).take(12)}.jar")
            if (!jar.isFile) {
                val tmp = File(jar.path + ".part").apply { delete() }
                // Same options Suwayomi uses; computeFrames so the JVM verifier (kept on) accepts the classes.
                // In memory: its own way of writing a JAR asks for the disk's details, refused to a container.
                val classes = ByteArrayOutputStream()
                Dex2jar.from(file).reUseReg(false).topoLogicalSort().skipDebug(true).optimizeSynchronized(false)
                    .dontSanitizeNames(true).computeFrames(true).doTranslate(classes)
                writeJar(classes.toByteArray(), tmp)
                check(tmp.renameTo(jar)) { "the converted extension could not be kept" }
            }
            // The APK itself too, for resources such as assets/i18n.
            arrayOf(jar.toURI().toURL(), file.toURI().toURL())
        } else {
            arrayOf(file.toURI().toURL())
        }
        val loader = ExtensionClassLoader(urls, javaClass.classLoader, manifest.pkg)

        val objects = try {
            createSources(manifest, loader)
        } catch (e: Throwable) {
            loader.close() // or Windows would keep the refused file locked
            throw e
        }
        return LoadedExtension(
            manifest, signer, objects, loader,
        )
    }

    /** [classes] holds, for each class: length and bytes of its name, length and bytes of its code. */
    private fun writeJar(classes: ByteArray, to: File) {
        val data = DataInputStream(classes.inputStream())
        val seen = HashSet<String>()
        ZipOutputStream(to.outputStream().buffered()).use { zip ->
            while (data.available() > 0) {
                val name = String(data.readNBytes(data.readInt()), Charsets.UTF_8)
                val code = data.readNBytes(data.readInt())
                if (!seen.add(name)) continue
                zip.putNextEntry(ZipEntry("$name.class"))
                zip.write(code)
                zip.closeEntry()
            }
        }
    }

    private fun createSources(manifest: Manifest, loader: ExtensionClassLoader): List<Shop> {
        val classes = CLASS_KEYS.firstNotNullOf { manifest.meta[it] }.toString()
        return classes.split(";").map { it.trim() }.filter { it.isNotEmpty() }.flatMap { cls ->
            val full = if (cls.startsWith(".")) manifest.pkg + cls else cls
            when (val obj = Class.forName(full, false, loader).getDeclaredConstructor().newInstance()) {
                is Source -> listOf(Shop(obj))
                is SourceFactory -> obj.createSources().map { Shop(it) }
                is AnimeSource -> listOf(Shop(obj))
                is AnimeSourceFactory -> obj.createSources().map { Shop(it) }
                else -> error("unknown source class ${obj.javaClass.name}")
            }
        }
    }

    /** SHA-256 of the signing certificate, the same value repositories publish as their key. */
    private fun signerOf(file: File): String =
        if (file.extension.equals("apk", true)) {
            val result = ApkVerifier.Builder(file).build().verify()
            if (!result.isVerified) error("${file.name}: APK signature does not verify: ${result.errors.joinToString()}")
            val certs = result.signerCertificates
            require(certs.size == 1) { "${file.name}: expected one signer, found ${certs.size}" }
            sha256(certs[0].encoded)
        } else {
            // Signed JAR: every class and resource must carry the same single signer.
            JarFile(file, true).use { jar ->
                val signers = mutableSetOf<String>()
                for (entry in jar.entries()) {
                    if (entry.isDirectory || entry.name.startsWith("META-INF/")) continue
                    jar.getInputStream(entry).use { it.readBytes() } // reading is what triggers verification
                    val certs = entry.certificates ?: error("${file.name}: unsigned entry ${entry.name}")
                    signers += sha256(certs[0].encoded)
                }
                require(signers.size == 1) { "${file.name}: entries signed by ${signers.size} keys" }
                signers.first()
            }
        }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
