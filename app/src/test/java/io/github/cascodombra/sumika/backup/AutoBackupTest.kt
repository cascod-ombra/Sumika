package io.github.cascodombra.sumika.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class AutoBackupTest {
    private val utc = ZoneOffset.UTC

    @Test
    fun `frequency interval mapping covers all options and defaults to off`() {
        assertNull(AutoBackupFrequency.OFF.intervalHours)
        assertEquals(6L, AutoBackupFrequency.EVERY_6_HOURS.intervalHours)
        assertEquals(24L, AutoBackupFrequency.DAILY.intervalHours)
        assertEquals(48L, AutoBackupFrequency.EVERY_2_DAYS.intervalHours)
        assertEquals(168L, AutoBackupFrequency.WEEKLY.intervalHours)

        assertEquals(AutoBackupFrequency.OFF, AutoBackupFrequency.fromHours(0))
        assertEquals(AutoBackupFrequency.EVERY_6_HOURS, AutoBackupFrequency.fromHours(6))
        assertEquals(AutoBackupFrequency.DAILY, AutoBackupFrequency.fromHours(24))
        assertEquals(AutoBackupFrequency.EVERY_2_DAYS, AutoBackupFrequency.fromHours(48))
        assertEquals(AutoBackupFrequency.WEEKLY, AutoBackupFrequency.fromHours(168))

        assertEquals(AutoBackupFrequency.OFF, AutoBackupFrequency.fromHours(-1))
        assertEquals(AutoBackupFrequency.OFF, AutoBackupFrequency.fromHours(12))
        assertEquals(AutoBackupFrequency.OFF, AutoBackupFrequency.fromHours(999))
    }

    @Test
    fun `keep last clamps to 1 through 10`() {
        assertEquals(1, AutoBackup.clampKeepLast(-5))
        assertEquals(1, AutoBackup.clampKeepLast(0))
        assertEquals(1, AutoBackup.clampKeepLast(1))
        assertEquals(3, AutoBackup.clampKeepLast(3))
        assertEquals(10, AutoBackup.clampKeepLast(10))
        assertEquals(10, AutoBackup.clampKeepLast(11))
        assertEquals(10, AutoBackup.clampKeepLast(100))
    }

    @Test
    fun `file name formats and parses round trip`() {
        val instant = Instant.parse("2026-12-20T19:59:26Z").toEpochMilli()
        val name = AutoBackup.formatFileName(instant, utc)
        assertEquals("sumika_auto_2026-12-20_19-59-26.sumika", name)
        assertEquals(instant, AutoBackup.parseBackupTime(name, utc))
    }

    @Test
    fun `parseBackupTime rejects unrelated and malformed names`() {
        assertNull(AutoBackup.parseBackupTime("sumika_2026-12-20.sumika", utc))
        assertNull(AutoBackup.parseBackupTime("sumika-sync.sumika", utc))
        assertNull(AutoBackup.parseBackupTime("notes.txt", utc))
        assertNull(AutoBackup.parseBackupTime("sumika_auto_2026-12-20_19-59-26 (1).sumika", utc))
        assertNull(AutoBackup.parseBackupTime("sumika_auto_2026-12-20_19-59-26.zip", utc))
        assertNull(AutoBackup.parseBackupTime("sumika_auto_2026-02-30_10-00-00.sumika", utc))
        assertNull(AutoBackup.parseBackupTime("sumika_auto_not-a-timestamp.sumika", utc))
        assertNull(AutoBackup.parseBackupTime("sumika_auto_.sumika", utc))
        assertNull(AutoBackup.parseBackupTime("prefix_sumika_auto_2026-12-20_19-59-26.sumika", utc))
    }

    @Test
    fun `selectFilesToDelete removes only oldest automatic backups beyond keepLast`() {
        val files = listOf(
            "sumika_2026-12-20.sumika",
            "sumika-sync.sumika",
            "sumika_auto_2026-12-03_08-00-00.sumika",
            "sumika_auto_2026-12-01_08-00-00.sumika",
            "important.pdf",
            "sumika_auto_2026-12-05_08-00-00.sumika",
            "sumika_auto_2026-12-02_08-00-00.sumika",
            "sumika_auto_2026-12-04_08-00-00.sumika",
            "sumika_auto_2026-12-01_08-00-00 (1).sumika",
        )
        val toDelete = AutoBackup.selectFilesToDelete(files, { it }, keepLast = 3, zone = utc)
        assertEquals(
            listOf(
                "sumika_auto_2026-12-01_08-00-00.sumika",
                "sumika_auto_2026-12-02_08-00-00.sumika",
            ),
            toDelete,
        )
    }

    @Test
    fun `selectFilesToDelete returns empty when count is at or below keepLast`() {
        val files = listOf(
            "sumika_auto_2026-12-01_08-00-00.sumika",
            "sumika_auto_2026-12-02_08-00-00.sumika",
            "sumika_auto_2026-12-03_08-00-00.sumika",
            "manual.sumika",
        )
        assertEquals(emptyList<String>(), AutoBackup.selectFilesToDelete(files, { it }, keepLast = 3, zone = utc))
        assertEquals(emptyList<String>(), AutoBackup.selectFilesToDelete(files, { it }, keepLast = 5, zone = utc))
    }

    @Test
    fun `selectFilesToDelete clamps keepLast when below 1`() {
        val files = listOf(
            "sumika_auto_2026-12-01_08-00-00.sumika",
            "sumika_auto_2026-12-02_08-00-00.sumika",
            "sumika_auto_2026-12-03_08-00-00.sumika",
        )
        val toDelete = AutoBackup.selectFilesToDelete(files, { it }, keepLast = 0, zone = utc)
        assertEquals(
            listOf(
                "sumika_auto_2026-12-01_08-00-00.sumika",
                "sumika_auto_2026-12-02_08-00-00.sumika",
            ),
            toDelete,
        )
    }

    @Test
    fun `selectFilesToDelete handles custom entry objects`() {
        data class FakeDoc(val id: Int, val displayName: String)
        val entries = listOf(
            FakeDoc(1, "sumika_auto_2026-12-02_12-00-00.sumika"),
            FakeDoc(2, "sumika_auto_2026-12-01_12-00-00.sumika"),
            FakeDoc(3, "other_file.sumika"),
        )
        val toDelete = AutoBackup.selectFilesToDelete(entries, { it.displayName }, keepLast = 1, zone = utc)
        assertEquals(listOf(FakeDoc(2, "sumika_auto_2026-12-01_12-00-00.sumika")), toDelete)
    }
}
