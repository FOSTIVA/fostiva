package com.fostiva.app.ui.theme

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Extracts a dominant color palette from an artwork [Bitmap] using the Palette API.
 *
 * Results drive:
 *  - Button tint in [PlayerControls]
 *  - MiniPlayer background tint
 *  - Overlay opacity on [ArtworkBackground]
 *
 * Couleurs de la page Lecture (accent du bouton ▶ et de la barre de progression) :
 *  - l'accent vient de la pochette (Vibrant → LightVibrant → DarkVibrant → dominante) ;
 *  - il est éclairci si besoin pour garder un contraste ≥ [PlayerAccentHarmony.MIN_CONTRAST]:1 sur le fond sombre
 *    de la page (une pochette très sombre ne donne plus un bouton invisible) ;
 *  - la couleur d'accompagnement n'est plus « la teinte sombre de la pochette » mais une HARMONIE de l'accent
 *    (analogue, split-complémentaire, triadique… selon sa teinte, voir [PlayerAccentHarmony]) : plus de variété.
 *
 * All extraction runs off the main thread via [withContext].
 */
object ArtworkPaletteExtractor {

    data class ArtworkPalette(
        /** Primary accent – used for active controls and highlights. */
        val accent: Color,
        /** Secondary accent – used for secondary controls. */
        val accentSecondary: Color,
        /** Recommended overlay alpha (0f–1f) to ensure text contrast ≥ 4.5:1. */
        val overlayAlpha: Float,
        /** True if the palette is considered dark (light text preferred). */
        val isDark: Boolean,
    )

    /** Fallback returned when no artwork is available. */
    val DefaultPalette = ArtworkPalette(
        accent = BrandPrimary,
        accentSecondary = BrandPrimaryDim,
        overlayAlpha = 0.55f,
        isDark = true,
    )

    /** Résumé d'une palette pour les LOGS (hexadécimal + contraste + recette d'harmonie). */
    fun describe(palette: ArtworkPalette): String {
        val c1 = ColorMath.contrast(palette.accent, NeutralDark950)
        val c2 = ColorMath.contrast(palette.accentSecondary, NeutralDark950)
        return "accent=${ColorMath.toCssHex(palette.accent)} (contraste %.1f:1), ".format(c1) +
                "accompagnement=${ColorMath.toCssHex(palette.accentSecondary)} (contraste %.1f:1, recette ${PlayerAccentHarmony.recipeName(palette.accent)}), ".format(c2) +
                "voile=${(palette.overlayAlpha * 100).toInt()} %"
    }

    /**
     * Extract a palette from [bitmap]. Always call from a coroutine.
     * The [bitmap] should be pre-scaled to ≤200×200 px before calling
     * to keep extraction fast (< 5 ms on mid-range hardware).
     */
    suspend fun extract(bitmap: Bitmap): ArtworkPalette = withContext(Dispatchers.Default) {
        val palette = Palette.from(bitmap).generate()

        // Priority: Vibrant → LightVibrant → DarkVibrant → dominant
        val vibrantSwatch = palette.vibrantSwatch
            ?: palette.lightVibrantSwatch
            ?: palette.darkVibrantSwatch
            ?: palette.dominantSwatch

        val rawAccent = vibrantSwatch
            ?.let { Color(it.rgb) }
            ?: DefaultPalette.accent

        // Contraste minimal sur le fond sombre de la page Lecture, puis harmonie déduite de l'accent.
        val accentColor = ColorMath.ensureContrast(rawAccent, NeutralDark950, PlayerAccentHarmony.MIN_CONTRAST)
        val accentSecondaryColor = PlayerAccentHarmony.secondaryFor(accentColor)

        val luminance = palette.dominantSwatch?.let { relativeLuminance(Color(it.rgb)) } ?: 0.2f
        val isDark = luminance < 0.35f

        // Compute overlay alpha so text contrast stays ≥ 4.5:1.
        // Darker artwork needs less overlay; bright artwork needs more.
        val overlayAlpha = when {
            luminance < 0.15f -> 0.45f
            luminance < 0.35f -> 0.55f
            luminance < 0.55f -> 0.65f
            else -> 0.72f
        }

        ArtworkPalette(
            accent = accentColor,
            accentSecondary = accentSecondaryColor,
            overlayAlpha = overlayAlpha,
            isDark = isDark,
        )
    }

    // ─── Private helpers ──────────────────────────────────────────────────────

    /** WCAG relative luminance for a [Color]. Range: 0.0 (black) – 1.0 (white). */
    private fun relativeLuminance(color: Color): Float {
        fun linearize(channel: Float): Float =
            if (channel <= 0.03928f) channel / 12.92f
            else Math.pow((channel + 0.055) / 1.055, 2.4).toFloat()

        val r = linearize(color.red)
        val g = linearize(color.green)
        val b = linearize(color.blue)
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }
}