package com.novacut.editor.engine

import android.graphics.Bitmap
import android.os.Build

/**
 * Media3's overlay shader blends as straight alpha: `getMixColor` multiplies the overlay
 * color by its alpha itself. Android decodes and draws bitmaps premultiplied, so a soft
 * edge gets multiplied twice and exports with a dark fringe (androidx/media#2774).
 *
 * This hands Media3 a straight-alpha copy of whatever bitmap an overlay produces,
 * copied again only when the source bitmap or its contents change. Media3 uploads the
 * texture inside the same getTextureId call, so reusing the copy between frames is safe,
 * and writing new pixels bumps its generation ID so Media3 uploads again.
 */
internal class StraightAlphaOverlayBitmap {
    private var source: Bitmap? = null
    private var sourceGeneration = 0
    private var straight: Bitmap? = null

    fun of(bitmap: Bitmap): Bitmap {
        if (!needsStraightCopy(bitmap)) return bitmap
        val cached = straight
        if (bitmap === source && bitmap.generationId == sourceGeneration && cached != null && !cached.isRecycled) {
            return cached
        }
        val target = cached?.takeIf {
            !it.isRecycled && it.isMutable && it.width == bitmap.width && it.height == bitmap.height &&
                it.config == Bitmap.Config.ARGB_8888
        } ?: Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        copyStraightAlpha(bitmap, target)
        source = bitmap
        sourceGeneration = bitmap.generationId
        straight = target
        return target
    }

    fun release() {
        straight?.takeIf { !it.isRecycled }?.recycle()
        straight = null
        source = null
    }
}

private fun needsStraightCopy(bitmap: Bitmap): Boolean =
    !bitmap.isRecycled && bitmap.hasAlpha() && bitmap.isPremultiplied && bitmap.config != Bitmap.Config.HARDWARE

/** Writes [source]'s colors into [target] with alpha left out of the color channels. */
internal fun copyStraightAlpha(source: Bitmap, target: Bitmap) {
    val width = source.width
    val height = source.height
    // getPixels always returns unpremultiplied colors, and setPixels stores them as given
    // once the target is marked straight.
    target.isPremultiplied = false
    val pixels = IntArray(width * height)
    source.getPixels(pixels, 0, width, 0, 0, width, height)
    target.setPixels(pixels, 0, width, 0, 0, width, height)
    // An Ultra HDR sticker's gain map lives beside the pixels, so it has to come along.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && source.hasGainmap()) {
        target.gainmap = source.gainmap
    }
}

/** A straight-alpha copy of a bitmap an overlay keeps for its whole life, recycling the original. */
internal fun straightAlphaReplacement(bitmap: Bitmap): Bitmap {
    if (!needsStraightCopy(bitmap)) return bitmap
    val copy = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    copyStraightAlpha(bitmap, copy)
    // The copy now shares the original's gain map, so leave that original to the collector.
    val sharesGainmap = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && copy.hasGainmap()
    if (!sharesGainmap) bitmap.recycle()
    return copy
}
