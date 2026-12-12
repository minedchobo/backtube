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
    fun displayTitleOfKoreanCovers() {
        assertEquals(
            "아이돌",
            BtLyrics.displayTitle("YOASOBI - 아이돌(アイドル) 한국어 커버ㅣKorean Coverㅣ한국어 버전 | 최애의 아이 OP | 요아소비 (cover by 조팡)")
        )
        assertEquals("아이돌", BtLyrics.displayTitle("【힐리아】최애의 흑역사│아이돌 한국어 COVER"))
        assertEquals("아이돌", BtLyrics.displayTitle("최애의 아이 OPㅣYOASOBI - 아이돌(アイドル)ㅣ한국어 커버 (Korean cover)"))
        assertEquals("밤을 달리다", BtLyrics.displayTitle("밤을 달리다 (夜に駆ける) 한국어 Cover by.JACK"))
    }

    @Test
    fun displayArtistFromLyricChannelTitles() {
        assertEquals("Katie Sky", BtLyrics.displayArtist("네 등대가 되어줄게 : Katie Sky - Monsters [가사/해석]", "H녀 부캐"))
        assertEquals(
            "BABYMONSTER",
            BtLyrics.displayArtist("💗세상이 끝나는 날까지 널 사랑해 : BABYMONSTER (베이비몬스터) - DESERVE [가사/해석/번역/lyrics]", "쏘플 soso playlist")
        )
        assertEquals("Monsters", BtLyrics.displayTitle("네 등대가 되어줄게 : Katie Sky - Monsters [가사/해석]"))
        // 채널 이름이 가수면 채널 이름 그대로, 커버는 부른 사람(채널)
        assertEquals("BLACKPINK", BtLyrics.displayArtist("BLACKPINK - ‘뛰어(JUMP)’ M/V", "BLACKPINK"))
        assertEquals("Lee WonSeok", BtLyrics.displayArtist("MONSTERS", "Lee WonSeok - Topic"))
        assertEquals("하루", BtLyrics.displayArtist("夜に駆ける - YOASOBI 한국어 커버", "하루"))
        assertEquals("H녀 부캐", BtLyrics.displayArtist("Monsters", "H녀 부캐"))
    }

    @Test
    fun displayTitleKeepsPlainOrOddTitles() {
        assertEquals("Shake It Off", BtLyrics.displayTitle("Shake It Off"))
        assertEquals("(Official Video)", BtLyrics.displayTitle("(Official Video)"))
        assertEquals("", BtLyrics.displayTitle(null))
    }
}
