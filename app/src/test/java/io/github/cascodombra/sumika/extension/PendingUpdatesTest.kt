package io.github.cascodombra.sumika.extension

import io.github.cascodombra.sumika.extension.repo.Available
import io.github.cascodombra.sumika.extension.repo.Store
import org.junit.Assert.assertEquals
import org.junit.Test

class PendingUpdatesTest {
    private val store = Store(indexUrl = "https://example.org/index.min.json", name = "Repo", badge = "", signingKey = "AA")

    private fun info(pkg: String, code: Long) = Extension.Info(pkg, pkg, "1.$code", code, 1.4, false, emptyList())
    private fun avail(pkg: String, code: Long) = Available(store, pkg, pkg, "", "", 1.4, code, "1.$code", emptySet(), false)

    @Test fun newerVersionIsAnUpdate() {
        val u = pendingUpdates(listOf(Extension.Loaded(info("a", 3), emptyList())), listOf(avail("a", 4), avail("b", 9)))
        assertEquals(listOf(4L), u.map { it.versionCode })
    }

    @Test fun sameOrOlderIsNot() {
        val installed = listOf(Extension.Loaded(info("a", 4), emptyList()))
        assertEquals(0, pendingUpdates(installed, listOf(avail("a", 4), avail("a", 2))).size)
    }

    @Test fun twoReposOfferTheNewest() {
        val u = pendingUpdates(listOf(Extension.Failed(info("a", 1), Problem.LoadError("x"))), listOf(avail("a", 2), avail("a", 5)))
        assertEquals(listOf(5L), u.map { it.versionCode })
    }
}
