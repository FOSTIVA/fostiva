package com.fostiva.app.dj.stats.catalog

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlin.math.abs
import kotlin.random.Random

/**
 * Fostiva — Page Statistiques : logique de fond dynamique PARTAGÉE entre l'aperçu
 * animé ([com.fostiva.app.ui.stats.DynamicStoryBackground], Compose) et
 * l'image de partage statique ([com.fostiva.app.dj.stats.share.ShareImageComposer],
 * Canvas Android) — voir discussion : "il faut que l'image partagée soit la
 * même que l'état actuel". Tout est dérivé UNIQUEMENT de [seed] via des
 * générateurs aléatoires seedés, donc rigoureusement déterministe des deux
 * côtés : même seed → même style, même palette, mêmes angles de rubans.
 */
enum class StoryBackgroundStyle { SPOTLIGHT, RIBBONS }

/** [angleDeg] ∈ [-35°, 35°] ; [widthFactor] plus petit pour les angles prononcés (rubans plus fins en biais). */
data class BandSpec(val angleDeg: Float, val widthFactor: Float)

object StoryBackgroundSpecs {

    private const val MAX_BAND_ANGLE_DEG = 35f

    fun styleFor(seed: Int): StoryBackgroundStyle {
        val styles = StoryBackgroundStyle.values()
        val index = (abs(seed) / 3) % styles.size
        return styles[index]
    }

    /** Fond jamais noir pur (voir discussion) — légèrement teinté par la palette de la carte. */
    fun baseColorFor(palette: StoryPalettes.Palette): Color = lerp(Color.Black, palette.tertiary, 0.14f)

    /**
     * Angle et largeur de chaque ruban — tirés une fois par [seed] via un générateur
     * seedé (déterministe). L'angle influence la largeur : plus le ruban est
     * penché, plus il est fin, pour un rendu plus organique et moins régulier
     * (voir discussion — "rendre le background encore plus aléatoire").
     */
    fun bandSpecsFor(seed: Int, bandCount: Int): List<BandSpec> {
        val rnd = Random(seed)
        return (0 until bandCount).map {
            val angle = rnd.nextFloat() * (2 * MAX_BAND_ANGLE_DEG) - MAX_BAND_ANGLE_DEG
            val widthFactor = lerpFloat(1.5f, 0.75f, abs(angle) / MAX_BAND_ANGLE_DEG)
            BandSpec(angleDeg = angle, widthFactor = widthFactor)
        }
    }

    fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}