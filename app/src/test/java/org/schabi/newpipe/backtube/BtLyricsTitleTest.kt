package org.schabi.newpipe.backtube

import org.junit.Assert.assertEquals
import org.junit.Test

class BtLyricsTitleTest {
    @Test
    fun displayTitleDropsArtistAndVideoTags() {
        assertEquals(
            "Bang Bang ft. Ariana Grande, Nicki Minaj",
            BtLyrics.displayTitle("Jessie J - Bang Bang ft. Ariana Grande, Nicki Minaj")
        )
        assertEquals("APT.", BtLyrics.displayTitle("ROSÉ & Bruno Mars - APT. (Official Music Video)"))
        assertEquals("GANGNAM STYLE", BtLyrics.displayTitle("PSY - GANGNAM STYLE(강남스타일) M/V"))
        assertEquals("アイドル", BtLyrics.displayTitle("YOASOBI「アイドル」 Official Music Video"))
        assertEquals("뛰어", BtLyrics.displayTitle("BLACKPINK - ‘뛰어(JUMP)’ M/V"))
        assertEquals("Golden", BtLyrics.displayTitle("“Golden” Official Lyric Video | KPop Demon Hunters"))
    }

    @Test
    fun displayTitleKeepsPlainOrOddTitles() {
        assertEquals("Shake It Off", BtLyrics.displayTitle("Shake It Off"))
        assertEquals("(Official Video)", BtLyrics.displayTitle("(Official Video)"))
        assertEquals("", BtLyrics.displayTitle(null))
    }
}
