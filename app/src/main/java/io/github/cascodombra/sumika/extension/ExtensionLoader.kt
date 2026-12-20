package io.github.cascodombra.sumika.extension

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import dalvik.system.DelegateLastClassLoader
import dalvik.system.PathClassLoader
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Carica le estensioni Tachiyomi/Mihon come "estensioni private": l'APK resta nella cartella interna
 * di Sumika (`files/exts/<pacchetto>.ext`) e le sue classi si caricano con un class loader, senza
 * installarlo in Android. Così non serve il permesso di installare app né la verifica sviluppatori.
 *
 * Regole: l'APK deve dichiarare la feature `tachiyomi.extension`, la lib 1.6, essere firmato con una
 * chiave che l'utente ha approvato, e un aggiornamento non può tornare indietro di versione né
 * cambiare chiave.
 */
/** Manga (Tachiyomi/Mihon) or anime (Aniyomi) extensions: same mechanism, different names. */
enum class ExtensionKind(
    val feature: String,
    val metaClass: String,
    val metaName: String,
    val metaLib: String,
    val metaNsfw: String,
    val labelPrefix: String,
    val dirName: String,
    val prefsName: String,
    val supportedLibs: List<Double>,
) {
    MANGA(
        "tachiyomi.extension", "tachiyomi.extension.class", "tachiyomix.name", "tachiyomix.extensionLib",
        "tachiyomix.contentWarning", "Tachiyomi: ", "exts", "sumika_extensions", listOf(1.6),
    ),
    ANIME(
        "tachiyomi.animeextension", "tachiyomi.animeextension.class", "aniyomix.name", "aniyomix.extensionLib",
        "aniyomix.contentWarning", "Aniyomi: ", "anime-exts", "sumika_anime_extensions", listOf(14.0, 16.0, 17.0),
    ),
}

class ExtensionLoader(val kind: ExtensionKind) {
    private val FEATURE = kind.feature
    private val META_CLASS = kind.metaClass
    private val META_NAME = kind.metaName
    private val META_LIB = kind.metaLib
    private val META_NSFW = kind.metaNsfw
    private val SUFFIX = "ext"

    val supportedLibs get() = kind.supportedLibs

    companion object {
        val MANGA = ExtensionLoader(ExtensionKind.MANGA)
        val ANIME = ExtensionLoader(ExtensionKind.ANIME)
    }

    @Suppress("DEPRECATION")
    private val FLAGS = PackageManager.GET_META_DATA or PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    fun dir(context: Context) = File(context.filesDir, kind.dirName).apply { mkdirs() }

    private fun fileOf(context: Context, pkg: String) = File(dir(context), "$pkg.$SUFFIX")

    /** Legge un APK senza caricarlo. null se non è un pacchetto Android leggibile. */
    fun readArchive(context: Context, apk: File): PackageInfo? =
        context.packageManager.getPackageArchiveInfo(apk.absolutePath, FLAGS)?.also { info ->
            info.applicationInfo?.let {
                if (it.sourceDir == null) it.sourceDir = apk.absolutePath
                if (it.publicSourceDir == null) it.publicSourceDir = apk.absolutePath
            }
        }

    fun isExtension(info: PackageInfo) = info.reqFeatures.orEmpty().any { it.name == FEATURE }

    /** Impronte SHA-256 dei certificati di firma, in esadecimale minuscolo. */
    fun signatures(info: PackageInfo): List<String> {
        val certs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val s = info.signingInfo ?: return emptyList()
            if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        return certs.orEmpty().map { sha256(it.toByteArray()) }
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun libVersion(info: PackageInfo): Double? {
        val meta = info.applicationInfo?.metaData
        return when (kind) {
            ExtensionKind.MANGA -> meta?.getFloat(META_LIB)?.takeUnless { it == 0f }?.toString()?.toDouble()
            // Aniyomi stores the lib as an int (14, 16, 17); older extensions only have it in versionName ("14.3").
            ExtensionKind.ANIME -> meta?.getInt(META_LIB)?.takeUnless { it == 0 }?.toDouble()
                ?: info.versionName?.substringBeforeLast('.')?.toDoubleOrNull()
        }
    }

    /** Controlla un APK prima di installarlo. Restituisce il motivo del rifiuto, o null se va bene. */
    fun check(context: Context, info: PackageInfo): Problem? {
        if (!isExtension(info)) return Problem.NotAnExtension
        val lib = libVersion(info)
        if (lib == null || lib !in supportedLibs) return Problem.UnsupportedLib(lib, supportedLibs)
        val sigs = signatures(info)
        if (sigs.isEmpty()) return Problem.Unsigned
        val current = fileOf(context, info.packageName).takeIf { it.isFile }?.let { readArchive(context, it) }
        if (current != null) {
            if (info.longVersionCompat() < current.longVersionCompat()) return Problem.Downgrade
            if (!sigs.containsAll(signatures(current))) return Problem.KeyChanged
        }
        return null
    }

    /** Copia l'APK nella cartella interna in sola lettura (Android 14 rifiuta codice scrivibile). */
    fun store(context: Context, apk: File, info: PackageInfo) {
        val target = fileOf(context, info.packageName)
        val staged = File(target.parentFile, "${target.name}.part")
        try {
            staged.delete()
            apk.copyTo(staged, overwrite = true)
            staged.setReadOnly()
            if (target.exists()) target.setWritable(true)
            if (!staged.renameTo(target)) throw IOException("cannot replace ${target.name}")
        } finally {
            staged.delete()
        }
    }

    fun remove(context: Context, pkg: String) {
        fileOf(context, pkg).apply { setWritable(true) }.delete()
    }

    /** Carica tutte le estensioni presenti; quelle con chiavi non approvate restano non caricate. */
    fun loadAll(context: Context, trusted: (List<String>) -> Boolean): List<Extension> =
        dir(context).listFiles().orEmpty()
            .filter { it.isFile && it.extension == SUFFIX }
            .mapNotNull { file ->
                if (file.canWrite()) file.setReadOnly()
                readArchive(context, file)?.let { load(context, it, trusted) }
            }
            .sortedBy { it.name.lowercase() }

    /** Dati di un'estensione letti dal suo APK. */
    fun describe(info: PackageInfo): Extension.Info {
        val meta = info.applicationInfo?.metaData
        return Extension.Info(
            pkg = info.packageName,
            name = (meta?.getString(META_NAME) ?: info.applicationInfo?.nonLocalizedLabel?.toString())
                ?.removePrefix(kind.labelPrefix)?.takeIf { it.isNotBlank() } ?: info.packageName,
            versionName = info.versionName.orEmpty(),
            versionCode = info.longVersionCompat(),
            lib = libVersion(info),
            nsfw = when (kind) {
                ExtensionKind.MANGA -> (meta?.getInt(META_NSFW) ?: 0) == 2
                ExtensionKind.ANIME -> (meta?.getInt(META_NSFW) ?: 0) > 0 || (meta?.getInt("tachiyomi.animeextension.nsfw") ?: 0) == 1
            },
            signatures = signatures(info),
        )
    }

    private fun load(context: Context, info: PackageInfo, trusted: (List<String>) -> Boolean): Extension {
        val meta = info.applicationInfo?.metaData
        val base = describe(info).copy(icon = saveIcon(context, info))
        val problem = check(context, info).takeUnless { it is Problem.Downgrade || it is Problem.KeyChanged }
        if (problem != null) return Extension.Failed(base, problem)
        if (!trusted(base.signatures)) return Extension.Failed(base, Problem.Untrusted)
        val classes = meta?.getString(META_CLASS)
        if (classes.isNullOrBlank()) return Extension.Failed(base, Problem.Malformed)
        return try {
            val apkPath = info.applicationInfo!!.sourceDir
            val loader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                DelegateLastClassLoader(apkPath, null, context.classLoader)
            } else {
                PathClassLoader(apkPath, null, context.classLoader)
            }
            val objects = classes.split(";").map { it.trim() }.filter { it.isNotEmpty() }.flatMap { cls ->
                val full = if (cls.startsWith(".")) info.packageName + cls else cls
                when (val obj = Class.forName(full, false, loader).getDeclaredConstructor().newInstance()) {
                    is Source -> listOf(obj)
                    is SourceFactory -> obj.createSources()
                    is AnimeSource -> listOf(obj)
                    is AnimeSourceFactory -> obj.createSources()
                    else -> error("unknown source class ${obj.javaClass.name}")
                }
            }
            Extension.Loaded(base, objects.filterIsInstance<Source>(), objects.filterIsInstance<AnimeSource>())
        } catch (e: Throwable) {
            val root = generateSequence(e) { it.cause }.last()
            Extension.Failed(base, Problem.LoadError("${root.javaClass.simpleName}: ${root.message.orEmpty()}"))
        }
    }

    /**
     * Saves the APK's icon once per version as a small PNG, so lists can show the site logo
     * without parsing the APK again.
     */
    private fun saveIcon(context: Context, info: PackageInfo): String? = runCatching {
        val dir = File(context.filesDir, "ext-icons/${kind.dirName}").apply { mkdirs() }
        val file = File(dir, "${info.packageName}-${info.longVersionCompat()}.png")
        if (file.length() == 0L) {
            dir.listFiles()?.filter { it.name.startsWith(info.packageName + "-") }?.forEach { it.delete() }
            val app = info.applicationInfo ?: return null
            if (app.icon == 0) return null
            val drawable = app.loadIcon(context.packageManager)
            val bitmap = androidx.core.graphics.drawable.DrawableCompat.wrap(drawable).let {
                val size = 128
                val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                it.setBounds(0, 0, size, size)
                it.draw(canvas)
                bmp
            }
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        android.net.Uri.fromFile(file).toString()
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun PackageInfo.longVersionCompat(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()
}

sealed interface Problem {
    data object NotAnExtension : Problem
    data class UnsupportedLib(val lib: Double?, val supported: List<Double>) : Problem
    data object Unsigned : Problem
    data object Untrusted : Problem
    data object Downgrade : Problem
    data object KeyChanged : Problem
    data object Malformed : Problem
    data class LoadError(val message: String) : Problem
}

sealed interface Extension {
    val info: Info
    val name get() = info.name

    data class Info(
        val pkg: String,
        val name: String,
        val versionName: String,
        val versionCode: Long,
        val lib: Double?,
        val nsfw: Boolean,
        val signatures: List<String>,
        /** The extension's own launcher icon (the site logo), saved as a file URI; null if it has none. */
        val icon: String? = null,
    )

    data class Loaded(
        override val info: Info,
        val sources: List<Source>,
        val animeSources: List<AnimeSource> = emptyList(),
    ) : Extension

    data class Failed(override val info: Info, val problem: Problem) : Extension
}
