package io.github.cascodombra.sumika.anime

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput
import io.github.cascodombra.sumika.anime.tv.TvSubtitles
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Locale

/** Subtitles added by the user from a file. [on] = shown in place of those of the video. */
internal class SubtitleFile(val name: String, val text: String, val on: Boolean = true, private val lines: List<TvSubtitles.Line> = TvSubtitles.lines(text)) {
    val readable get() = lines.isNotEmpty()

    fun used(on: Boolean) = SubtitleFile(name, text, on, lines)

    /** What is said at [ms]; more at the same time are all shown, as far as they fit on a screen. */
    fun at(ms: Long): String {
        val said = LinkedHashSet<String>()
        for (line in lines) {
            if (line.start > ms || said.size >= 12) break
            if (ms < line.end) said += line.text
        }
        return said.asSequence().flatMap { it.lineSequence() }.take(12).joinToString("\n") { it.take(500) }
    }
}

/** What is shown under an episode now, for a television. The delays are in milliseconds, below zero = earlier. */
internal class SubtitleChoice(val file: SubtitleFile?, val fileDelay: Int, val trackDelay: Int)

/** Subtitle files, one per episode, copied into the app; and how late or early each series shows its subtitles. */
internal object Subtitles {
    private const val TAG = "Subtitles"
    private const val MAX_BYTES = 5 * 1024 * 1024
    private const val DELAYS = "subtitle_delays"

    /** One at a time and in order: turned off and on again quickly, the last one counts. */
    val io = Dispatchers.IO.limitedParallelism(1)

    @Serializable
    private class Stored(val name: String, val text: String, val on: Boolean)

    private fun stored(c: Context, episodeId: Long) = File(File(c.filesDir, "anime-subtitles"), "$episodeId.json")

    fun load(c: Context, episodeId: Long): SubtitleFile? {
        val file = stored(c, episodeId)
        if (!file.isFile) return null
        return runCatching { Json.decodeFromString<Stored>(file.readText()).let { SubtitleFile(it.name, it.text, it.on) } }
            .onFailure { Log.w(TAG, "Unreadable subtitles ep=$episodeId", it) }.getOrNull()
    }

    /** Null = none any more. */
    fun save(c: Context, episodeId: Long, subtitles: SubtitleFile?) {
        val file = stored(c, episodeId)
        if (subtitles == null) { file.delete(); return }
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeText(Json.encodeToString(Stored.serializer(), Stored(subtitles.name, subtitles.text, subtitles.on)))
        if (!part.renameTo(file)) { part.delete(); throw java.io.IOException("Could not save the subtitles") }
    }

    /** The file chosen by the user; null when there is nothing to show in it. */
    fun open(c: Context, uri: Uri): SubtitleFile? {
        val bytes = c.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                // A video picked by mistake.
                if (out.size() > MAX_BYTES) return null
            }
            out.toByteArray()
        } ?: return null
        val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        return SubtitleFile(name?.ifBlank { null } ?: uri.lastPathSegment.orEmpty(), decode(bytes)).takeIf { it.readable }
    }

    /** Many files are not UTF-8 and do not say so: then the usual one for the [language] of the phone. */
    fun decode(bytes: ByteArray, language: String = Locale.getDefault().language): String {
        fun byte(i: Int) = bytes.getOrNull(i)?.toInt()?.and(0xFF)
        when {
            byte(0) == 0xEF && byte(1) == 0xBB && byte(2) == 0xBF -> return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            byte(0) == 0xFF && byte(1) == 0xFE -> return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            byte(0) == 0xFE && byte(1) == 0xFF -> return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            byte(1) == 0 -> return String(bytes, Charsets.UTF_16LE)
            byte(0) == 0 -> return String(bytes, Charsets.UTF_16BE)
        }
        try {
            // Unlike String(), this one stops at what is not UTF-8.
            return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
        }
        val usual = when (language) {
            "ru", "uk", "bg", "sr", "mk", "be" -> "windows-1251"
            "pl", "cs", "sk", "hu", "ro", "hr", "sl", "bs", "sq" -> "windows-1250"
            "el" -> "windows-1253"
            "tr", "az" -> "windows-1254"
            "he", "iw" -> "windows-1255"
            "ar", "fa", "ur" -> "windows-1256"
            "lt", "lv", "et" -> "windows-1257"
            "vi" -> "windows-1258"
            "th" -> "windows-874"
            "ja" -> "Shift_JIS"
            "ko" -> "EUC-KR"
            "zh" -> "GB18030"
            else -> "windows-1252"
        }
        return String(bytes, runCatching { Charset.forName(usual) }.getOrDefault(Charsets.ISO_8859_1))
    }

    // Apart from the settings: those go into backups, where the number of a series means nothing.
    private fun key(animeId: Long, file: Boolean) = if (file) "file_$animeId" else "track_$animeId"

    /** Files and the subtitles of the source rarely have the same delay: each has its own. */
    fun delay(c: Context, animeId: Long, file: Boolean): Int = c.getSharedPreferences(DELAYS, Context.MODE_PRIVATE).getInt(key(animeId, file), 0)

    fun setDelay(c: Context, animeId: Long, file: Boolean, ms: Int) = c.getSharedPreferences(DELAYS, Context.MODE_PRIVATE).edit().apply {
        if (ms == 0) remove(key(animeId, file)) else putInt(key(animeId, file), ms)
    }.apply()
}

/** How late the subtitles of the video itself are shown; below zero = earlier. Heard after a seek. */
internal class SubtitleDelay { @Volatile var ms = 0 }

/** The usual renderers, with the one of the subtitles living [delay] behind (or ahead of) the video. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class DelayedSubtitles(context: Context, private val delay: SubtitleDelay) : DefaultRenderersFactory(context) {
    override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {
        val usual = ArrayList<Renderer>()
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, usual)
        usual.mapTo(out) { Shifted(it) }
    }

    private inner class Shifted(renderer: Renderer) : ForwardingRenderer(renderer) {
        private var shiftUs = 0L

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            shiftUs = delay.ms * 1000L
            super.render(positionUs - shiftUs, elapsedRealtimeUs)
        }

        // Late subtitles never get to the end of the video, and ExoPlayer tells where the end is only to its own
        // TextRenderer: neither must keep the episode from ending.
        override fun isEnded() = shiftUs > 0 || isCurrentStreamFinal || super.isEnded()
    }
}
