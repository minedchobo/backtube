package org.schabi.newpipe.backtube

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BtMixTalkTest {
    @Test
    fun lecturesAndLessonsAreTalk() {
        assertTrue(BtMix.isTalk("빠르게 작곡 실력이 느는 사람들의 공통점", "미디생활"))
        assertTrue(BtMix.isTalk("1인칭 2인칭 3인칭 ? 단수 복수 ? 현재형 동사", "아람쌤"))
        assertTrue(BtMix.isTalk("English personal pronouns easy for elementary", "그린티_영어교실"))
        assertTrue(BtMix.isTalk("Koreans Eat Sweet Potato with KIMCHI", "2인칭 시점의 Haru"))
        assertTrue(BtMix.isTalk("[02] Volume 1 Unit 17: What is the third person", "고딸영어"))
        assertTrue(BtMix.isTalk("POINT OF VIEW | First person, Second person", "Learn Easy English"))
        assertTrue(BtMix.isTalk("Spanish 101 - Learn Personal Pronouns", "BASIC SPANISH"))
    }

    @Test
    fun songsAndCoversAreNotTalk() {
        assertFalse(BtMix.isTalk("ヨルシカ - 2人称 (OFFICIAL VIDEO)", "ヨルシカ / n-buna Official"))
        assertFalse(BtMix.isTalk("ポスト春 ( 포스트봄 ) | ヨルシカ ( 요루시카 )", "글집"))
        assertFalse(BtMix.isTalk("ヒロイン / miyamura (cover)", "miyamura"))
        assertFalse(BtMix.isTalk("Taylor Swift - Love Story (Taylor's Version)", "Taylor Swift"))
        assertFalse(BtMix.isTalk("Learn to Fly", "Foo Fighters"))
        assertFalse(BtMix.isTalk("Unspecial", "TAEYEON"))
        assertTrue(BtMix.looksLikeMusic("ポスト春 ( 포스트봄 ) | ヨルシカ ( 요루시카 )", "글집"))
    }
}
