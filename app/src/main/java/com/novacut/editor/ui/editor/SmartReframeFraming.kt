package com.novacut.editor.ui.editor

import androidx.annotation.StringRes
import com.novacut.editor.R
import com.novacut.editor.ai.AiFeatures
import com.novacut.editor.ai.reframePosition
import com.novacut.editor.engine.SmartReframeEngine
import com.novacut.editor.model.Clip
import com.novacut.editor.model.KeyframeProperty

/** How Smart Reframe picked its framing, with the message that tells the user so. */
internal enum class ReframeOutcome(@StringRes val messageRes: Int) {
    NO_CLIP(R.string.vm_reframed_toast),
    FACES(R.string.vm_reframed_toast),
    NO_CONSENT(R.string.vm_reframed_without_faces_toast),
    NO_FACE_MODEL(R.string.vm_reframed_no_face_model_toast),

    /** Face tracking ran and found no face, so the crop follows the busiest region. */
    NO_FACE_FOUND(R.string.vm_reframed_no_face_found_toast),
}

/** Framing around the busiest part of the picture, for when faces can't be tracked. */
internal suspend fun AiFeatures.saliencyFraming(
    clip: Clip,
    targetRatio: Float,
): SmartReframeEngine.ReframeFraming? {
    val suggestion = suggestCrop(clip.sourceUri, targetRatio)
    if (!suggestion.confidence.isFinite() || suggestion.confidence < 0.1f) return null
    val (x, y) = reframePosition(
        suggestion.centerX, suggestion.centerY, suggestion.sourceAspectRatio, targetRatio
    )
    return SmartReframeEngine.ReframeFraming(positionX = x, positionY = y, keyframes = emptyList())
}

/** Fills the frame at [framing], replacing any earlier pan. */
internal fun Clip.reframed(framing: SmartReframeEngine.ReframeFraming): Clip = copy(
    fillFrame = true,
    positionX = framing.positionX,
    positionY = framing.positionY,
    scaleX = 1f,
    scaleY = 1f,
    keyframes = keyframes.filterNot {
        it.property == KeyframeProperty.POSITION_X || it.property == KeyframeProperty.POSITION_Y
    } + framing.keyframes,
)
