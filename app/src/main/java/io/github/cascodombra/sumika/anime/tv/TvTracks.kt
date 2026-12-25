package io.github.cascodombra.sumika.anime.tv

import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.util.Locale

/**
 * A sound or subtitles to choose from while the video is on a television. No two in a list have the same [label].
 * [file] = added by the user.
 */
internal class TvTrack(val label: String, val language: String?, val selected: Boolean, val file: Boolean = false)

/** Subtitles not read yet. [main] = to be shown when nothing was ever chosen. */
internal class TvText(val label: String?, val language: String?, val main: Boolean, val read: () -> String?)

/** What goes to the television and what else could. [text] are the subtitles chosen, to be shown [lateMs] later. */
internal class TvShow(val media: TvMedia, val audio: List<TvTrack>, val subtitles: List<TvTrack>, val text: String?, val lateMs: Int)

@androidx.annotation.OptIn(UnstableApi::class)
internal object TvTracks {
    /** Names to show for tracks that have a name, a language, both or none. */
    fun labels(tracks: List<Pair<String?, String?>>): List<String> {
        val plain = tracks.mapIndexed { i, (name, language) ->
            name?.ifBlank { null } ?: language?.ifBlank { null }?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } } ?: "Track ${i + 1}"
        }
        val seen = HashMap<String, Int>()
        return plain.map { l ->
            val n = (seen[l] ?: 0) + 1
            seen[l] = n
            if (plain.count { it == l } > 1) "$l $n" else l
        }
    }

    /**
     * Which subtitles to show, or -1. Same choice as on the phone: those [picked] by name now, the [language] last used
     * ("off" = none), the main ones.
     */
    fun subtitle(all: List<TvText>, labels: List<String>, picked: String?, language: String?): Int {
        if (language == "off") return -1
        labels.indexOf(picked).let { if (picked != null && it >= 0) return it }
        all.indexOfFirst { it.language != null && it.language.equals(language, ignoreCase = true) }.let { if (it >= 0) return it }
        all.indexOfFirst { sameLanguage(it.language, language) }.let { if (it >= 0) return it }
        return all.indexOfFirst { it.main }
    }

    /** "it", "ita" and "it-IT" are the same. */
    fun sameLanguage(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        fun plain(s: String) = Util.normalizeLanguageCode(s).orEmpty().substringBefore('-')
        return a.equals(b, ignoreCase = true) || plain(a) == plain(b)
    }
}
