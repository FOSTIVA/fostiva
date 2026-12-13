package com.fostiva.app.ui.background

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fostiva.app.ui.theme.ArtworkPaletteExtractor

/**
 * Fostiva — Scène « spotlights » animée de la page Lecture (chanson sans pochette).
 *
 * NOUVEAU FICHIER. Trois pièces :
 *  - [rememberSceneController] : horloge d'animation (≈ 30 images/s, ralentie en pause), palette courante et
 *    transition de palette entre deux chansons ;
 *  - [SceneBackdrop] : la scène plein écran (faisceaux et flaques de lumière SI le réglage « Spotlights » est actif, ondes vues
 *    du dessus, poussières) + voiles de lisibilité ;
 *  - [SceneCoverTile] : la même scène, version carrée (ondes + cœur lumineux), à la place de la pochette absente.
 * Le dessin lui-même est dans [SceneRenderer] (partagé avec le widget).
 *
 * Transition de palette : quand la chanson change, les couleurs glissent de l'ancienne palette vers la nouvelle
 * en [PALETTE_FADE_MS] ms (pas de saut brusque) ; la nouvelle palette est toujours différente de la précédente
 * ([ScenePalettes.indexDistinctFrom]), y compris si l'écran Lecture a été quitté entre-temps ([ScenePaletteMemory]).
 */

/** Mémoire de processus : dernière palette choisie, pour garantir deux palettes distinctes d'une chanson à l'autre. */
internal object ScenePaletteMemory {
    @Volatile var lastSeed: Long? = null
    @Volatile var lastIndex: Int? = null
}

private const val PALETTE_FADE_MS = 2600
private const val FRAME_INTERVAL_S = 0.033f
private const val CLOCK_WRAP_S = 7200f

@Stable
class SceneController internal constructor(
    internal val renderer: SceneRenderer,
    internal val seed: Long,
    private val clock: androidx.compose.runtime.State<Float>,
    private val progress: Animatable<Float, *>,
    private val fromPalette: androidx.compose.runtime.State<ScenePalette>,
    private val toPalette: androidx.compose.runtime.State<ScenePalette>,
    private val traits: androidx.compose.runtime.State<SceneTraits>,
    /** Palette d'accent (boutons, curseur…) correspondant à la palette CIBLE de cette chanson. */
    val accent: ArtworkPaletteExtractor.ArtworkPalette,
) {
    internal fun currentPalette(): ScenePalette =
        ScenePalettes.lerp(fromPalette.value, toPalette.value, progress.value)

    internal fun drawBackdrop(scope: DrawScope, showBeams: Boolean) = with(scope) {
        drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, size.height, clock.value, currentPalette(), traits.value, seed, showBeams) }
    }

    internal fun drawCover(scope: DrawScope) = with(scope) {
        drawIntoCanvas { renderer.drawCover(it.nativeCanvas, minOf(size.width, size.height), clock.value, currentPalette(), traits.value, seed) }
    }
}

/**
 * @param seed     graine de la chanson (voir [ScenePalettes.seedOf]) : disposition des projecteurs + palette
 * @param traits   BPM / énergie déjà analysés (le tempo bouge quand ils arrivent, sans réinitialiser la scène)
 * @param playing  false = animation ralentie (la scène « s'endort » quand la lecture est en pause)
 * @param onLog    journalisation (catégorie BACKGROUND) : palette choisie, transitions
 */
@Composable
fun rememberSceneController(
    seed: Long,
    traits: SceneTraits,
    playing: Boolean,
    onLog: (tag: String, message: String) -> Unit,
): SceneController {
    val renderer = remember(seed) { SceneRenderer(seed) }
    val traitsState = rememberUpdatedState(traits)

    // Palette cible : choisie UNE fois par chanson, distincte de la précédente
    val targetIndex = remember(seed) {
        val idx = if (ScenePaletteMemory.lastSeed == seed) ScenePaletteMemory.lastIndex ?: ScenePalettes.indexFor(seed)
        else ScenePalettes.indexDistinctFrom(seed, ScenePaletteMemory.lastIndex)
        ScenePaletteMemory.lastSeed = seed
        ScenePaletteMemory.lastIndex = idx
        idx
    }
    val targetPalette = remember(targetIndex) { ScenePalettes.get(targetIndex) }

    val from = remember { mutableStateOf(targetPalette) }
    val to = remember { mutableStateOf(targetPalette) }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(targetIndex) {
        // Si une transition est en cours, on repart de la couleur réellement affichée (pas de saut).
        val shown = ScenePalettes.lerp(from.value, to.value, progress.value)
        if (to.value != targetPalette) {
            from.value = shown
            to.value = targetPalette
            onLog("Scène", "palette #$targetIndex « ${ScenePalettes.name(targetIndex)} » (graine=$seed, tempo effectif ${"%.0f".format(ScenePalettes.effectiveBpm(traitsState.value.bpm, seed))} BPM, énergie ${"%.2f".format(traitsState.value.energy)}) — fondu ${PALETTE_FADE_MS} ms")
            progress.snapTo(0f)
            progress.animateTo(1f, tween(PALETTE_FADE_MS, easing = FastOutSlowInEasing))
        } else {
            onLog("Scène", "palette #$targetIndex « ${ScenePalettes.name(targetIndex)} » (graine=$seed) — première apparition, sans fondu")
            progress.snapTo(1f)
        }
    }

    // Horloge : ≈ 30 images/s, vitesse réduite en pause
    val clock = remember { mutableFloatStateOf(0f) }
    val speed by animateFloatAsState(if (playing) 1f else 0.12f, tween(900), label = "sceneSpeed")
    val speedState = rememberUpdatedState(speed)
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                if (last == 0L) last = now
                val dt = (now - last) / 1_000_000_000f
                if (dt >= FRAME_INTERVAL_S) {
                    clock.floatValue = (clock.floatValue + dt.coerceAtMost(0.1f) * speedState.value) % CLOCK_WRAP_S
                    last = now
                }
            }
        }
    }

    val accent = remember(targetIndex) {
        ArtworkPaletteExtractor.ArtworkPalette(
            accent = Color(ScenePalettes.lerp(targetPalette.beamA, android.graphics.Color.WHITE, 0.12f)),
            accentSecondary = Color(targetPalette.beamB),
            overlayAlpha = 0.55f,
            isDark = true,
        )
    }
    return remember(renderer, accent, progress) {
        SceneController(renderer, seed, clock, progress, from, to, traitsState, accent)
    }
}

/**
 * Scène plein écran + voiles haut/bas pour garder le texte blanc lisible.
 * @param showBeams faisceaux (spotlights) et flaques de lumière : réglage Préférences › Apparence, désactivé par défaut.
 */
@Composable
fun SceneBackdrop(controller: SceneController, modifier: Modifier = Modifier, showBeams: Boolean = false) {
    Box(modifier = modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().drawBehind { controller.drawBackdrop(this, showBeams) })
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.32f), Color.Transparent, Color.Black.copy(alpha = 0.48f)))
            )
        )
    }
}

/** Version carrée de la scène, à la place de la pochette absente (ondes concentriques vues du dessus). */
@Composable
fun SceneCoverTile(controller: SceneController, modifier: Modifier = Modifier, corner: Dp = 20.dp) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(corner))
            .drawBehind { controller.drawCover(this) },
    )
}

/** Tuile neutre (sans scène animée) : modes « Pochettes uniquement », « Fond personnalisé » et « Aucun ». */
@Composable
fun NeutralCoverTile(modifier: Modifier = Modifier, corner: Dp = 20.dp) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(corner))
            .background(Color.White.copy(alpha = 0.10f)),
    ) {
        Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = Color.White.copy(alpha = 0.55f), modifier = Modifier.size(56.dp))
    }
}