@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.player

import android.graphics.Color
import android.graphics.Typeface
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView

/**
 * Caption styling that blends captions into the picture instead of sitting on
 * top of it in the player's factory default.
 *
 * The presets are the ones subtitle users actually ask for:
 *  - Cinema: white text in a soft translucent box, slightly above the bottom
 *    edge, so it reads over both dark and bright scenes without covering the
 *    picture the way a solid box does;
 *  - Outline: no box at all, a black outline instead — the BBC/iPlayer
 *    approach, which never hides the image;
 *  - Minimal: white with a drop shadow, for people who want captions to be
 *    barely there;
 *  - High contrast: yellow on solid black, for low-vision viewing.
 *
 * The size, box opacity and how far the captions sit from the bottom edge are
 * all adjustable, and embedded styles are ignored so the settings always win.
 */
enum class CaptionTone(val label: String) {
    CINEMA("Cinema"),
    OUTLINE("Outline"),
    MINIMAL("Minimal"),
    HIGH_CONTRAST("High contrast");

    fun next(): CaptionTone = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromString(name: String?): CaptionTone =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: CINEMA
    }
}

/**
     * Independent caption axes (the four [CaptionTone] presets now only
     * seed the defaults for installs that predate the axes). Fonts are
     * the platform faces; "rounded" has no Android system face and is
     * honestly not offered — condensed uses the system condensed family
     * when the device ships one. Border thickness is not variable in
     * media3, so the choices are the real edge types.
     */
enum class CaptionFont(val label: String) {
    DEFAULT("Sans"),
    BOLD("Sans bold"),
    SERIF("Serif"),
    MONOSPACE("Monospace"),
    CONDENSED("Condensed");

    fun next(): CaptionFont = entries[(ordinal + 1) % entries.size]
    fun typeface(): Typeface = when (this) {
        DEFAULT -> Typeface.DEFAULT
        BOLD -> Typeface.DEFAULT_BOLD
        SERIF -> Typeface.SERIF
        MONOSPACE -> Typeface.MONOSPACE
        CONDENSED -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    }

    companion object {
        fun fromString(name: String?): CaptionFont? =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

enum class CaptionTextColor(val label: String, val colorValue: Int) {
    WHITE("White", Color.WHITE),
    YELLOW("Yellow", Color.YELLOW),
    CYAN("Cyan", Color.argb(255, 0, 229, 255)),
    GREEN("Green", Color.argb(255, 105, 240, 174)),
    ORANGE("Orange", Color.argb(255, 255, 171, 64));

    fun next(): CaptionTextColor = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromString(name: String?): CaptionTextColor? =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

enum class CaptionBorder(val label: String) {
    NONE("None"),
    OUTLINE("Outline"),
    SHADOW("Soft shadow"),
    RAISED("Raised"),
    DEPRESSED("Depressed");

    fun next(): CaptionBorder = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromString(name: String?): CaptionBorder? =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

data class SubtitleStyle(
    /** 80..150, 100 = player default. */
    val sizePercent: Int = 100,
    /** 0..100 opacity of the caption box. */
    val backgroundPercent: Int = 55,
    /** How far from the bottom edge the captions sit, in percent of height. */
    val bottomPercent: Int = 8,
    val tone: CaptionTone = CaptionTone.CINEMA,
    val font: CaptionFont = CaptionFont.DEFAULT,
    val textColor: CaptionTextColor = CaptionTextColor.WHITE,
    val border: CaptionBorder = CaptionBorder.NONE
) {
    fun nextSize(): SubtitleStyle {
        val i = SIZES.indexOf(sizePercent).takeIf { it >= 0 } ?: 1
        return copy(sizePercent = SIZES[(i + 1) % SIZES.size])
    }

    fun nextBackground(): SubtitleStyle {
        val i = BACKGROUNDS.indexOf(backgroundPercent).takeIf { it >= 0 } ?: 2
        return copy(backgroundPercent = BACKGROUNDS[(i + 1) % BACKGROUNDS.size])
    }

    fun nextBottom(): SubtitleStyle {
        val i = BOTTOMS.indexOf(bottomPercent).takeIf { it >= 0 } ?: 2
        return copy(bottomPercent = BOTTOMS[(i + 1) % BOTTOMS.size])
    }

    fun nextTone(): SubtitleStyle = copy(tone = tone.next())

    fun nextFont(): SubtitleStyle = copy(font = font.next())
    fun nextTextColor(): SubtitleStyle = copy(textColor = textColor.next())
    fun nextBorder(): SubtitleStyle = copy(border = border.next())

    val sizeLabel: String get() = "$sizePercent%"
    val backgroundLabel: String get() = if (backgroundPercent <= 0) "No box" else "$backgroundPercent%"
    val bottomLabel: String get() = "$bottomPercent% up"

    companion object {
        val SIZES = listOf(80, 100, 115, 130, 150, 175)
        val BACKGROUNDS = listOf(0, 35, 55, 75, 100)
        val BOTTOMS = listOf(3, 5, 8, 12, 16)

        /** media3's DEFAULT_TEXT_SIZE_FRACTION: the 100% baseline. */
        const val BASE_TEXT_FRACTION = 0.0533f

        fun from(sizePercent: Int, backgroundPercent: Int, bottomPercent: Int, tone: String?): SubtitleStyle =
            from(sizePercent, backgroundPercent, bottomPercent, tone, null, null, null)

        /**
         * Axes not yet stored derive from the legacy tone preset, so an
         * established Cinema/Outline/Minimal/High-contrast choice keeps
         * looking exactly as it did before the axes existed.
         */
        fun from(
            sizePercent: Int,
            backgroundPercent: Int,
            bottomPercent: Int,
            tone: String?,
            font: String?,
            textColor: String?,
            border: String?
        ): SubtitleStyle {
            val legacy = CaptionTone.fromString(tone)
            return SubtitleStyle(
                sizePercent = sizePercent,
                backgroundPercent = backgroundPercent,
                bottomPercent = bottomPercent,
                tone = legacy,
                font = CaptionFont.fromString(font) ?: when (legacy) {
                    CaptionTone.HIGH_CONTRAST -> CaptionFont.BOLD
                    else -> CaptionFont.DEFAULT
                },
                textColor = CaptionTextColor.fromString(textColor) ?: when (legacy) {
                    CaptionTone.HIGH_CONTRAST -> CaptionTextColor.YELLOW
                    else -> CaptionTextColor.WHITE
                },
                border = CaptionBorder.fromString(border) ?: when (legacy) {
                    CaptionTone.OUTLINE -> CaptionBorder.OUTLINE
                    CaptionTone.MINIMAL -> CaptionBorder.SHADOW
                    else -> CaptionBorder.NONE
                }
            )
        }
    }
}

fun SubtitleStyle.toCaptionStyle(): CaptionStyleCompat {
    val background = if (backgroundPercent <= 0) Color.TRANSPARENT
        else Color.argb(backgroundPercent * 255 / 100, 0, 0, 0)
    val (edgeType, edgeColor) = when (border) {
        CaptionBorder.NONE -> CaptionStyleCompat.EDGE_TYPE_NONE to Color.TRANSPARENT
        CaptionBorder.OUTLINE -> CaptionStyleCompat.EDGE_TYPE_OUTLINE to Color.BLACK
        CaptionBorder.SHADOW -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW to Color.BLACK
        CaptionBorder.RAISED -> CaptionStyleCompat.EDGE_TYPE_RAISED to Color.BLACK
        CaptionBorder.DEPRESSED -> CaptionStyleCompat.EDGE_TYPE_DEPRESSED to Color.BLACK
    }
    return CaptionStyleCompat(textColor.colorValue, background, Color.TRANSPARENT, edgeType, edgeColor, font.typeface())
}

/**
 * Apply to a PlayerView's subtitle view. Embedded styles are disabled on
 * purpose: a track that ships its own font and colour would otherwise ignore
 * every setting here.
 */
fun PlayerView.applySubtitleStyle(style: SubtitleStyle) {
    val view = subtitleView ?: return
    view.setApplyEmbeddedStyles(false)
    view.setApplyEmbeddedFontSizes(false)
    view.setStyle(style.toCaptionStyle())
    view.setFractionalTextSize(SubtitleStyle.BASE_TEXT_FRACTION * (style.sizePercent / 100f))
    view.setBottomPaddingFraction((style.bottomPercent / 100f).coerceIn(0f, 0.5f))
}
