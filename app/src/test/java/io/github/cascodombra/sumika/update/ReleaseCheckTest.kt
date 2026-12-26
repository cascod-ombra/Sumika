package io.github.cascodombra.sumika.update

import io.github.cascodombra.sumika.update.ReleaseCheck.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseCheckTest {

    private val sha = "a".repeat(64)

    private fun asset(
        name: String = "sumika-0.02.apk",
        size: Long = 1000,
        digest: String? = "sha256:$sha",
        url: String = "https://github.com/cascod-ombra/Sumika/releases/download/x/sumika.apk",
    ) = buildString {
        append("""{"name":"$name","size":$size,"browser_download_url":"$url"""")
        if (digest != null) append(""","digest":"$digest"""")
        append("}")
    }

    private fun release(tag: String, assets: List<String> = listOf(asset()), body: String = "", draft: Boolean = false) =
        """{"tag_name":"$tag","draft":$draft,"html_url":"https://github.com/r/$tag","body":${quote(body)},"assets":[${assets.joinToString(",")}]}"""

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private val current = Version(0, 1, 0)

    @Test fun parsesVersions() {
        assertEquals(Version(0, 1, 0), ReleaseCheck.parseVersion("0.01(alpha)"))
        assertEquals(Version(0, 1, 0), ReleaseCheck.parseVersion("v0.01-alpha"))
        assertEquals(Version(0, 10, 0), ReleaseCheck.parseVersion("v0.10-alpha"))
        assertEquals(Version(1, 2, 3), ReleaseCheck.parseVersion("1.2.3"))
        assertNull(ReleaseCheck.parseVersion("alpha"))
        assertNull(ReleaseCheck.parseVersion("v1"))
        assertNull(ReleaseCheck.parseVersion("v1.2.3.4"))
        assertNull(ReleaseCheck.parseVersion(""))
    }

    @Test fun zeroTenIsNewerThanZeroNine() {
        assertTrue(ReleaseCheck.parseVersion("v0.10-alpha")!! > ReleaseCheck.parseVersion("0.09(alpha)")!!)
    }

    @Test fun picksNewestAndLabelsIt() {
        val body = "[${release("v0.02-alpha")},${release("v0.04-alpha")},${release("v0.03-alpha")}]"
        val r = ReleaseCheck.pick(body, current)!!
        assertEquals("0.04(alpha)", r.label)
        assertEquals(Version(0, 4, 0), r.version)
        assertEquals(sha, r.apk!!.sha256)
    }

    @Test fun nothingNewerGivesNull() {
        assertNull(ReleaseCheck.pick("[${release("v0.01-alpha")}]", current))
        assertNull(ReleaseCheck.pick("[]", current))
    }

    @Test fun releasesOfTheWindowsAppAreNotForThePhone() {
        val zip = asset(name = "Sumika-9.99-alpha-windows.zip")
        // Whatever its number and its files, and even alone in the list.
        for (files in listOf(listOf(zip), listOf(asset()), emptyList())) {
            assertNull(ReleaseCheck.pick("[${release("windows-9.99-alpha", files)}]", current))
            val both = "[${release("windows-9.99-alpha", files)},${release("v0.02-alpha")}]"
            assertEquals("0.02(alpha)", ReleaseCheck.pick(both, current)!!.label)
        }
    }

    @Test fun skipsDraftsAndForeignTags() {
        val body = "[${release("v0.05-alpha", draft = true)},${release("android-9.0-beta")},${release("nightly")}]"
        assertNull(ReleaseCheck.pick(body, current))
    }

    @Test fun rejectsBadApks() {
        val bad = listOf(
            asset(digest = null),
            asset(digest = "sha1:abc"),
            asset(digest = "sha256:xyz"),
            asset(size = 0),
            asset(size = ReleaseCheck.MAX_APK + 1),
            asset(url = "http://insecure/sumika.apk"),
            asset(name = "notes.txt"),
        )
        for (a in bad) {
            val r = ReleaseCheck.pick("[${release("v0.02-alpha", listOf(a))}]", current)!!
            assertNull("should reject $a", r.apk)
        }
    }

    @Test fun importantMarkerAndNotes() {
        val body = "<!-- sumika-update: important -->\n## What's new\n- **Faster** `reader`\n\n"
        val r = ReleaseCheck.pick("[${release("v0.02-alpha", body = body)}]", current)!!
        assertTrue(r.important)
        assertEquals("What's new\n- Faster reader", r.notes)
        assertFalse(ReleaseCheck.isImportant("important, but no marker"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonListThrows() {
        ReleaseCheck.pick("""{"message":"API rate limit exceeded"}""", current)
    }
}
