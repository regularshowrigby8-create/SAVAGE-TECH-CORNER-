@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.player

import android.graphics.Color
import android.util.Rational
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.nova.tv.player.engine.ResizeMode

/**
 * Pure aspect-ratio helpers shared by TV (`PlayerSurface`) and Mobile (`MobilePlayer`).
 * Fixes distorted/cropped/stretched playback on 20:9 phones, 4:3/21:9 content, and
 * rotation / PiP transitions.
 */
object AspectRatioRules {
    /** Maps [ResizeMode] to Media3's `AspectRatioFrameLayout` resize mode constant. */
    fun toPlayerViewResizeMode(mode: ResizeMode): Int = when (mode) {
        ResizeMode.AUTO, ResizeMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        ResizeMode.CROP -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        ResizeMode.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        ResizeMode.FIT_16_9, ResizeMode.FIT_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    /** Optional forced container aspect ratio for `16:9` / `4:3`, else `null` (use real video ratio). */
    fun forcedContainerRatio(mode: ResizeMode): Float? = when (mode) {
        ResizeMode.FIT_16_9 -> 16f / 9f
        ResizeMode.FIT_4_3 -> 4f / 3f
        else -> null
    }

    /**
     * Computes the true display aspect ratio (`width * pixelWidthHeightRatio / height`),
     * returning `null` if the video dimensions are unknown or invalid.
     */
    fun displayAspectRatio(width: Int, height: Int, pixelWidthHeightRatio: Float = 1f): Float? {
        if (width <= 0 || height <= 0) return null
        val par = if (pixelWidthHeightRatio.isFinite() && pixelWidthHeightRatio > 0f) pixelWidthHeightRatio else 1f
        val ratio = (width.toFloat() * par) / height.toFloat()
        return ratio.takeIf { it.isFinite() && it in 0.25f..4.5f }
    }

    /** Pure JVM-testable numerator/denominator pair clamped to Android PiP bounds (`0.42 .. 2.38`). */
    fun safePipPair(width: Int, height: Int, pixelWidthHeightRatio: Float = 1f): Pair<Int, Int> {
        val raw = displayAspectRatio(width, height, pixelWidthHeightRatio) ?: (16f / 9f)
        val clamped = raw.coerceIn(0.42f, 2.38f)
        val denom = 1000
        val numer = (clamped * denom).toInt().coerceIn(420, 2380)
        return numer to denom
    }

    /**
     * Clamps a ratio to Android's valid Picture-in-Picture bounds (`1/2.39 .. 2.39/1`)
     * so `PictureInPictureParams.Builder.setAspectRatio` never throws `IllegalArgumentException`.
     */
    fun safePipRational(width: Int, height: Int, pixelWidthHeightRatio: Float = 1f): Rational {
        val (numer, denom) = safePipPair(width, height, pixelWidthHeightRatio)
        return Rational(numer, denom)
    }
}

/**
 * Applies [mode] cleanly to a Media3 [PlayerView], keeping shutter background pure black
 * and updating the inner `AspectRatioFrameLayout` ratio explicitly so rotation, PiP,
 * and anamorphic/4:3/21:9 videos never render stretched or squashed.
 */
fun PlayerView.applyResizeMode(
    mode: ResizeMode,
    videoWidth: Int = 0,
    videoHeight: Int = 0,
    pixelWidthHeightRatio: Float = 1f
) {
    setShutterBackgroundColor(Color.BLACK)
    resizeMode = AspectRatioRules.toPlayerViewResizeMode(mode)
    val contentFrame = findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
        ?: return
    val forced = AspectRatioRules.forcedContainerRatio(mode)
    val target = forced ?: AspectRatioRules.displayAspectRatio(videoWidth, videoHeight, pixelWidthHeightRatio)
    if (target != null) {
        contentFrame.setAspectRatio(target)
    }
    contentFrame.resizeMode = AspectRatioRules.toPlayerViewResizeMode(mode)
    contentFrame.requestLayout()
}
