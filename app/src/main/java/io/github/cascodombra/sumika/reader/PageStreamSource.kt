package io.github.cascodombra.sumika.reader

import eu.kanade.tachiyomi.source.model.Page
import java.io.InputStream

/** A source whose pages are read from the device instead of downloaded (local files). */
interface PageStreamSource {
    fun openPage(page: Page): InputStream
}
