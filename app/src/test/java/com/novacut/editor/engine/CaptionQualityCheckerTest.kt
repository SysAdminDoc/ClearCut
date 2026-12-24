package com.novacut.editor.engine

import com.novacut.editor.model.Caption
import com.novacut.editor.model.CaptionStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionQualityCheckerTest {

    private val rules = CaptionQualityRules()

    private fun kinds(vararg captions: Caption) =
        CaptionQualityChecker.check(captions.toList(), rules).map { it.captionId to it.kind }.toSet()

    @Test
    fun eachDefectIsFlaggedOnItsOwnCaptionAndCleanCaptionsPass() {
        val clean = Caption(id = "clean", text = "Hello there", startTimeMs = 0L, endTimeMs = 2_000L)
        assertTrue(CaptionQualityChecker.check(listOf(clean), rules).isEmpty())

        // 40 visible characters in one second is 40 cps, over the 20 cps adult limit.
        val fast = Caption(id = "fast", text = "a".repeat(40), startTimeMs = 10_000L, endTimeMs = 11_000L)
        val blink = Caption(id = "blink", text = "Hi", startTimeMs = 20_000L, endTimeMs = 20_500L)
        val lingering = Caption(id = "linger", text = "Still here", startTimeMs = 30_000L, endTimeMs = 38_000L)
        val tall = Caption(id = "tall", text = "one\ntwo\nthree", startTimeMs = 40_000L, endTimeMs = 43_000L)
        val wide = Caption(id = "wide", text = "w ".repeat(25).trim(), startTimeMs = 50_000L, endTimeMs = 54_000L)
        val first = Caption(id = "first", text = "First", startTimeMs = 60_000L, endTimeMs = 62_000L)
        val second = Caption(id = "second", text = "Second", startTimeMs = 61_500L, endTimeMs = 63_000L)
        val high = Caption(id = "high", text = "Up top", startTimeMs = 70_000L, endTimeMs = 72_000L, style = CaptionStyle(positionY = 0.02f))
        val empty = Caption(id = "empty", text = "Gone", startTimeMs = 80_000L, endTimeMs = 80_000L)

        val found = kinds(fast, blink, lingering, tall, wide, first, second, high, empty)
        assertEquals(
            setOf(
                "fast" to CaptionIssueKind.READING_SPEED,
                "blink" to CaptionIssueKind.TOO_SHORT,
                "linger" to CaptionIssueKind.TOO_LONG,
                "tall" to CaptionIssueKind.TOO_MANY_LINES,
                "wide" to CaptionIssueKind.LINE_TOO_LONG,
                "first" to CaptionIssueKind.OVERLAP,
                "high" to CaptionIssueKind.OUTSIDE_SAFE_AREA,
                "empty" to CaptionIssueKind.INVALID_TIMING,
            ),
            found,
        )
    }

    @Test
    fun theChildrensReadingSpeedIsStricter() {
        // 18 cps passes the adult limit and fails the children's one.
        val caption = Caption(id = "c", text = "a".repeat(36), startTimeMs = 0L, endTimeMs = 2_000L)
        assertTrue(CaptionQualityChecker.check(listOf(caption), rules).isEmpty())
        val strict = CaptionQualityChecker.check(
            listOf(caption),
            rules.copy(maxCharsPerSecond = CaptionQualityRules.CHILDREN_CPS),
        )
        assertEquals(listOf(CaptionIssueKind.READING_SPEED), strict.map { it.kind })
        assertEquals(18f, strict.single().measured, 0.01f)
    }
}
