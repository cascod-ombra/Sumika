package io.github.cascodombra.sumika.anime.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TvSubtitlesTest {
    @Test fun webVtt() = assertEquals(
        "1\n00:00:01,500 --> 00:00:03,000\nCiao\nmondo & co\n\n",
        TvSubtitles.toSrt("WEBVTT\r\n\r\nNOTE x\r\n\r\nid\r\n00:01.500 --> 00:03.000 align:start\r\n<i>Ciao</i>\r\n<c.red>mondo</c> &amp; co\r\n"),
    )

    @Test fun assKeepsCommasAndDropsDrawings() = assertEquals(
        "1\n00:00:02,000 --> 00:00:04,120\nSì, certo\nok\n\n",
        TvSubtitles.toSrt(
            "[Script Info]\n[Events]\nFormat: Layer, Start, End, Style, Text\nDialogue: 0,0:00:02.00,0:00:04.12,Main,{\\an8}Sì, certo\\Nok\n" +
                "Dialogue: 0,0:00:02.00,0:00:04.12,Sign,{\\p1}m 0 0 l 1 1\nComment: 0,0:00:02.00,0:00:04.12,Main,no\n",
        ),
    )

    @Test fun shiftedWithAStreamThatStartsLater() {
        val srt = TvSubtitles.toSrt("1\n00:10:00,000 --> 00:10:02,000\ngone\n\n2\n00:10:04,000 --> 00:10:08,000\nhalf\n\n3\n01:00:00,000 --> 01:00:01,000\nlater\n", 605_000)!!
        assertFalse(srt.contains("gone"))
        assertEquals("1\n00:00:00,000 --> 00:00:03,000\nhalf\n\n2\n00:49:55,000 --> 00:49:56,000\nlater\n\n", srt)
    }

    @Test fun nothingReadable() {
        assertNull(TvSubtitles.toSrt(""))
        assertNull(TvSubtitles.toSrt("<html>404</html>"))
        assertNull(TvSubtitles.toSrt("[Events]\nDialogue: broken"))
    }
}
