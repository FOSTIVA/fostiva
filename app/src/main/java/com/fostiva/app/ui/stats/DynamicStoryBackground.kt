package com.fostiva.app.ui.stats

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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

/**
 * v2 — CORRECTIF DÉBORDEMENT : un Canvas Compose ne rogne PAS ce qu'il dessine. Les rubans (inclinés, de -30 % à +130 % de
 * la hauteur) et les halos des spots sortaient donc du cadre et s'affichaient sous/sur la barre de notifications dans le
 * lecteur (fond de l'entrée Aux). Les deux styles sont maintenant rognés aux limites de leur cadre (`clipToBounds`) :
 * rien ne dépasse, ni dans le lecteur ni dans les cartes Statistiques.
 *
 * Fostiva — Page Statistiques : fond dynamique de la Story. Toute la logique
 * (choix du style, angles/largeurs des rubans, couleur de base) vit dans
 * [StoryBackgroundSpecs], PARTAGÉE avec [com.fostiva.app.dj.stats.share.ShareImageComposer]
 * pour que l'image partagée reproduise fidèlement ce qui était affiché à l'écran.
 */
@Composable
fun DynamicStoryBackground(seed: Int, modifier: Modifier = Modifier) {
    val palette = remember(seed) { StoryPalettes.paletteFor(seed) }
    when (StoryBackgroundSpecs.styleFor(seed)) {
        StoryBackgroundStyle.SPOTLIGHT -> SpotlightBackground(palette, seed, modifier)
        StoryBackgroundStyle.RIBBONS -> RibbonBackground(palette, seed, modifier)
    }
}

/**
 * Style "spots" — trois taches de couleur radiales qui dérivent lentement à des
 * vitesses différentes (va-et-vient infini), bord doux façon spot lumineux.
 */
@Composable
private fun SpotlightBackground(palette: StoryPalettes.Palette, seed: Int, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "spotlight_bg_$seed")

    val t1 by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Reverse),
        label = "blob1",
    )
    val t2 by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(13000, easing = LinearEasing), RepeatMode.Reverse),
        label = "blob2",
    )
    val t3 by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(16000, easing = LinearEasing), RepeatMode.Reverse),
        label = "blob3",
    )

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .background(StoryBackgroundSpecs.baseColorFor(palette)),
    ) {
        val w = size.width
        val h = size.height

        drawSpotlight(
            center = Offset(StoryBackgroundSpecs.lerpFloat(0.10f, 0.55f, t1) * w, StoryBackgroundSpecs.lerpFloat(0.15f, 0.55f, t1) * h),
            radius = w * 0.85f,
            color = palette.primary,
        )
        drawSpotlight(
            center = Offset(StoryBackgroundSpecs.lerpFloat(0.90f, 0.45f, t2) * w, StoryBackgroundSpecs.lerpFloat(0.80f, 0.30f, t2) * h),
            radius = w * 0.75f,
            color = palette.secondary,
        )
        drawSpotlight(
            center = Offset(StoryBackgroundSpecs.lerpFloat(0.50f, 0.20f, t3) * w, StoryBackgroundSpecs.lerpFloat(0.90f, 0.55f, t3) * h),
            radius = w * 0.65f,
            color = palette.tertiary,
        )
    }
}

private fun DrawScope.drawSpotlight(center: Offset, radius: Float, color: Color) {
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

/**
 * Style "rubans" — bandes diagonales colorées qui défilent en continu, limitant
 * la part de fond sombre à l'écran. CORRECTIF (voir discussion) : chaque ruban a
 * désormais son propre angle et sa propre largeur (tirés une fois par seed via
 * [StoryBackgroundSpecs.bandSpecsFor], donc reproductibles côté partage), pour
 * un rendu moins régulier/plus organique qu'une rotation globale unique.
 */
@Composable
private fun RibbonBackground(palette: StoryPalettes.Palette, seed: Int, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "ribbon_bg_$seed")
    val shift by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(12000, easing = LinearEasing), RepeatMode.Restart),
        label = "shift",
    )

    val colors = remember(seed) {
        listOf(palette.primary, palette.secondary, palette.tertiary, palette.primary, palette.secondary, palette.tertiary)
    }
    val bandSpecs = remember(seed) { StoryBackgroundSpecs.bandSpecsFor(seed, colors.size) }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .background(StoryBackgroundSpecs.baseColorFor(palette)),
    ) {
        val w = size.width
        val h = size.height
        val bandCount = colors.size
        val baseBandHeight = h / bandCount * 1.7f

        for (i in 0 until bandCount) {
            drawBand(
                spec = bandSpecs[i],
                progress = ((i.toFloat() / bandCount) + shift) % 1f,
                w = w,
                h = h,
                baseBandHeight = baseBandHeight,
                color = colors[i],
            )
        }
    }
}

private fun DrawScope.drawBand(spec: BandSpec, progress: Float, w: Float, h: Float, baseBandHeight: Float, color: Color) {
    val y = progress * (h * 1.6f) - h * 0.3f
    val bandHeight = baseBandHeight * spec.widthFactor

    rotate(degrees = spec.angleDeg, pivot = Offset(w / 2f, y + bandHeight / 2f)) {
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