package org.schabi.newpipe.backtube

import org.junit.Assert.assertEquals
import org.junit.Test

class BtLyricsWordTimeTest {
    @Test
    fun removesWordTimestamps() {
        assertEquals("恋になって愛になって", BtLyrics.stripWordTimes("恋に<00:07.910>なって<00:08.808>愛に<00:09.428>なって"))
        assertEquals("こっそりざわざわ 心は真っ赤んなって", BtLyrics.stripWordTimes("こっそり<00:04.029>ざわざわ <00:04.812>心は<00:05.509>真っ赤んなって"))
        assertEquals("Hello world", BtLyrics.stripWordTimes("<00:01.00> Hello <00:01.50> world"))
        assertEquals("plain line", BtLyrics.stripWordTimes("plain line"))
    }

    @Test
    fun lineTextIsClean() {
        assertEquals("嫌 ああ嫌々", BtLyrics.Line(1000, "嫌 <00:45.674>ああ嫌々").text)
    }
}
