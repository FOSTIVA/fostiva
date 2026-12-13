package com.fostiva.app.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import com.fostiva.app.dj.stats.catalog.BandSpec
import com.fostiva.app.dj.stats.catalog.StoryBackgroundSpecs
import com.fostiva.app.dj.stats.catalog.StoryBackgroundStyle
import com.fostiva.app.dj.stats.catalog.StoryPalettes
import com.fostiva.app.ui.theme.StatsCanvasBackground
import com.fostiva.app.ui.theme.StatsCanvasInk
import kotlin.math.abs

/**
 * Couleurs fixes du Dashboard patchwork : fond uni clair aux neutres de l'app (rose très pâle, plus de crème) ;
 * les cadres, eux, sont tous colorés. Valeurs centralisées dans ui/theme/ColorPalettes.kt.
 */
object PatchworkColors {
    val Background = StatsCanvasBackground
    val Ink = StatsCanvasInk
}

/**
 * Horloge d'animation PARTAGÉE par tous les cadres du patchwork : une seule boucle d'images
 * pour tout l'écran (au lieu de 2-3 transitions infinies par cadre), lue uniquement pendant
 * le DESSIN des fonds (aucune recomposition par image). Mise en pause quand rien n'est visible
 * (voir StatsScreen : pas d'animation sous le plein écran).
 */
@Stable
class PatchworkClock(startAt: Float = 0f) {
    var timeSec: Float by mutableFloatStateOf(startAt)
}

@Composable
fun rememberPatchworkClock(running: Boolean, startAt: Float = 0f): PatchworkClock {
    val clock = remember { PatchworkClock(startAt) }
    LaunchedEffect(running) {
        if (running) {
            var last = androidx.compose.runtime.withFrameNanos { it }
            while (true) {
                val now = androidx.compose.runtime.withFrameNanos { it }
                clock.timeSec += (now - last) / 1_000_000_000f
                last = now
            }
        }
    }
    return clock
}

/**
 * Fond animé d'un cadre : EXACTEMENT les mêmes styles (spots lumineux ou rubans), palettes et
 * angles que la Story (voir StoryBackgroundSpecs / StoryPalettes / DynamicStoryBackground),
 * mais piloté par l'horloge partagée. Le même [seed] donne le même rendu dans le cadre, en
 * plein écran et sur l'image partagée. Un petit décalage de phase dérivé du seed évite que
 * tous les cadres bougent en parfaite synchronisation.
 */
@Composable
fun PatchworkBackground(seed: Int, clock: PatchworkClock, modifier: Modifier = Modifier) {
    val palette = remember(seed) { StoryPalettes.paletteFor(seed) }
    val style = remember(seed) { StoryBackgroundSpecs.styleFor(seed) }
    val base = remember(seed) { StoryBackgroundSpecs.baseColorFor(palette) }
    val bandSpecs = remember(seed) { StoryBackgroundSpecs.bandSpecsFor(seed, RIBBON_COUNT) }
    val phase = remember(seed) { (abs(seed) % 97) * 1.73f }

    Canvas(modifier = modifier.background(base)) {
        val t = clock.timeSec + phase
        when (style) {
            StoryBackgroundStyle.SPOTLIGHT -> drawSpots(palette, t)
            StoryBackgroundStyle.RIBBONS -> drawRibbons(palette, bandSpecs, t)
        }
    }
}

private const val RIBBON_COUNT = 6

/** Aller-retour 0→1→0 (équivalent de RepeatMode.Reverse), pour x ≥ 0. */
private fun triangle(x: Float): Float {
    val f = x % 2f
    return if (f <= 1f) f else 2f - f
}

private fun DrawScope.drawSpots(palette: StoryPalettes.Palette, t: Float) {
    val w = size.width
    val h = size.height
    val t1 = triangle(t / 9f)
    val t2 = triangle(t / 13f)
    val t3 = triangle(t / 16f)
    val lerp = StoryBackgroundSpecs::lerpFloat

    drawSpot(Offset(lerp(0.10f, 0.55f, t1) * w, lerp(0.15f, 0.55f, t1) * h), w * 0.85f, palette.primary)
    drawSpot(Offset(lerp(0.90f, 0.45f, t2) * w, lerp(0.80f, 0.30f, t2) * h), w * 0.75f, palette.secondary)
    drawSpot(Offset(lerp(0.50f, 0.20f, t3) * w, lerp(0.90f, 0.55f, t3) * h), w * 0.65f, palette.tertiary)
}

private fun DrawScope.drawSpot(center: Offset, radius: Float, color: Color) {
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color.copy(alpha = 0.55f), color.copy(alpha = 0f)),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
}

private fun DrawScope.drawRibbons(palette: StoryPalettes.Palette, specs: List<BandSpec>, t: Float) {
    val w = size.width
    val h = size.height
    val colors = listOf(palette.primary, palette.secondary, palette.tertiary, palette.primary, palette.secondary, palette.tertiary)
    val shift = (t / 12f) % 1f
    val baseBandHeight = h / colors.size * 1.7f

    for (i in colors.indices) {
        val progress = ((i.toFloat() / colors.size) + shift) % 1f
        val y = progress * (h * 1.6f) - h * 0.3f
        val bandHeight = baseBandHeight * specs[i].widthFactor
        val color = colors[i]
        rotate(degrees = specs[i].angleDeg, pivot = Offset(w / 2f, y + bandHeight / 2f)) {
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    listOf(color.copy(alpha = 0f), color.copy(alpha = 0.6f), color.copy(alpha = 0f)),
                ),
                topLeft = Offset(-w * 0.3f, y),
                size = Size(w * 1.6f, bandHeight),
                cornerRadius = CornerRadius(bandHeight / 2f, bandHeight / 2f),
            )
        }
    }
}