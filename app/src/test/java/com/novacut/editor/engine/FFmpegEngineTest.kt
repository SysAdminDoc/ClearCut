package com.novacut.editor.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class FFmpegEngineTest {

    @Test
    fun msToSeconds_zero() {
        assertEquals("0.000", FFmpegEngine.msToSeconds(0L))
    }

    @Test
    fun msToSeconds_exactSecond() {
        assertEquals("1.000", FFmpegEngine.msToSeconds(1000L))
    }

    @Test
    fun msToSeconds_fractional() {
        assertEquals("1.500", FFmpegEngine.msToSeconds(1500L))
    }

    @Test
    fun msToSeconds_subMillisecondPrecision() {
        assertEquals("0.001", FFmpegEngine.msToSeconds(1L))
    }

    @Test
    fun msToSeconds_largeValue() {
        assertEquals("3600.000", FFmpegEngine.msToSeconds(3600000L))
    }

    @Test
    fun escapeConcatPath_noSpecialChars() {
        assertEquals("video.mp4", FFmpegEngine.escapeConcatPath("video.mp4"))
    }

    @Test
    fun escapeConcatPath_singleQuote() {
        assertEquals("it'\\''s.mp4", FFmpegEngine.escapeConcatPath("it's.mp4"))
    }

    @Test
    fun escapeConcatPath_multipleSingleQuotes() {
        assertEquals("a'\\''b'\\''c", FFmpegEngine.escapeConcatPath("a'b'c"))
    }

}
