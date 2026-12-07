package org.schabi.newpipe.backtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BtLyricsScriptTest {
    private val jaLyrics = "君の毎日に僕は似合わないかな\n白い空から雪が落ちた\n別にいいさと吐き出したため息が"
    private val enLyrics = "The first thing I remember you were walking away\nYou said you'd never come back"
    private val koLyrics = "내 몸이 확 머리가 휙\n돌아가 어때 지금 기분이"

    @Test
    fun japaneseSongNeedsJapaneseLyrics() {
        assertFalse(BtLyrics.scriptOk("ヒロイン / miyamura (cover) miyamura", enLyrics))
        assertTrue(BtLyrics.scriptOk("ヒロイン / miyamura (cover) miyamura", jaLyrics))
        // 번역 제목(영어)이어도 실제 제목이 일본어면 일본어 가사만
        assertFalse(BtLyrics.scriptOk("Heroine miyamura ヒロイン / miyamura (cover)", enLyrics))
    }

    @Test
    fun koreanTitleAllowsKoreanOrJapanese() {
        assertTrue(BtLyrics.scriptOk("히로인 커버", koLyrics))
        assertTrue(BtLyrics.scriptOk("히로인 커버", jaLyrics))
        assertFalse(BtLyrics.scriptOk("히로인 커버", enLyrics))
    }

    @Test
    fun latinTitleAcceptsAnything() {
        assertTrue(BtLyrics.scriptOk("Heroine SUNMI", koLyrics))
        assertTrue(BtLyrics.scriptOk("Shake It Off Taylor Swift", enLyrics))
    }

    @Test
    fun coverWithSingerAfterSlash() {
        assertEquals("ヒロイン" to null, BtLyrics.coverParts("ヒロイン / miyamura (cover)"))
        assertEquals("あぶく" to "ヨルシカ", BtLyrics.coverParts("あぶく(ヨルシカ)／ダズビー COVER"))
    }
}
