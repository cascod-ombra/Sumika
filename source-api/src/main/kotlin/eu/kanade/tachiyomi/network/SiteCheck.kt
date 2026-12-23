package eu.kanade.tachiyomi.network

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * A site that wants to see a person before it answers. [url] is the address it refused, to be opened with the
 * same [userAgent] and [headers]: the pass it gives is only good for the browser that asked for it.
 */
class SiteCheck(val host: String, val url: String, val headers: Map<String, String> = emptyMap(), val userAgent: String? = null) {

    companion object {
        private val waiting = ConcurrentHashMap<String, SiteCheck>()
        private val MESSAGE = Regex("""(\S+) wants to check that you are human""")

        fun message(host: String) = "$host wants to check that you are human"

        /** The check behind an error shown on screen. By its text, which survives extensions that wrap or copy errors and queues saved to disk. */
        fun find(error: String?): SiteCheck? {
            val host = error?.let { MESSAGE.find(it) }?.groupValues?.get(1) ?: return null
            return waiting[host] ?: SiteCheck(host, "https://$host/")
        }

        internal fun ask(check: SiteCheck): SiteCheckException {
            waiting[check.host] = check
            return SiteCheckException(check)
        }
    }
}

/** The invisible attempt was not enough: only the user can pass this check. */
class SiteCheckException(val check: SiteCheck) : IOException(SiteCheck.message(check.host))
