package com.novacut.editor.ui.editor

import android.net.Uri
import com.novacut.editor.model.Caption
import com.novacut.editor.model.Clip
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CaptionExportReviewTest {

    private val context = RuntimeEnvironment.getApplication()

    private fun timeline(vararg captions: Caption) = listOf(
        Track(
            type = TrackType.VIDEO,
            index = 0,
            clips = listOf(
                Clip(
                    sourceUri = Uri.parse("file:///clip.mp4"),
                    sourceDurationMs = 60_000L,
                    timelineStartMs = 5_000L,
                    trimStartMs = 0L,
                    trimEndMs = 60_000L,
                    captions = captions.toList(),
                )
            ),
        )
    )

    @Test
    fun subtitleExportWaitsForOneLookAtTheCurrentWarnings() {
        val review = CaptionExportReview()
        val blink = Caption(id = "blink", text = "Hi", startTimeMs = 0L, endTimeMs = 300L)

        val first = review.blockedMessage(timeline(blink), context)
        assertNotNull("the first export shows the warnings instead of writing", first)
        assertTrue(first!!.startsWith("1 "))
        assertNull("exporting again with the same captions goes ahead", review.blockedMessage(timeline(blink), context))

        val edited = blink.copy(text = "Hey", endTimeMs = 400L)
        assertNotNull("a change to the warnings asks again", review.blockedMessage(timeline(edited), context))
        assertNull(review.blockedMessage(timeline(Caption(text = "Fine", startTimeMs = 0L, endTimeMs = 2_000L)), context))
    }
}
