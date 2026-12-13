package com.fostiva.app.ui.playlists

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.fostiva.app.R
import kotlin.math.roundToInt

/**
 * Fostiva — Réorganisation d'une playlist par glisser-déposer (poignée « ≡ » à droite de chaque piste).
 *
 * Même principe que la file de lecture (poignée, ligne tenue décollée avec une ombre, déplacement enregistré au
 * relâchement) avec en plus : les autres lignes s'écartent pour montrer où la piste va tomber, et la liste défile toute
 * seule quand on approche du haut ou du bas de l'écran.
 *
 * Le geste démarre dès qu'on fait glisser la poignée (l'appui long sur une ligne reste réservé à la sélection).
 * L'état ne connaît que des INDEX de la liste affichée ; l'enregistrement (ordre de la playlist) est fait par l'écran.
 *
 * CORRECTIFS (1re version : la piste tenue disparaissait, le glisser saccadait, un trou restait au relâchement) :
 *  1. `Modifier.shadow()` ROGNE par défaut son contenu à ses propres limites : la ligne, translatée hors de son
 *     emplacement d'origine, était donc coupée = invisible, et le fond opaque resté en place formait un « trou ».
 *     L'ombre est maintenant portée par la couche graphique elle-même (sans rognage) et le fond la suit.
 *  2. Toutes les lignes se recomposaient à CHAQUE image du glisser (le décalage de chaque ligne était lu pendant la
 *     composition) → saccades. Le décalage est maintenant une valeur dérivée : seules les lignes qui s'écartent
 *     réellement se recomposent, le reste du mouvement est lu pendant le dessin (aucune recomposition).
 *  3. Au relâchement, les autres lignes « rebondissaient » (leur animation d'écart repartait de ±1 ligne alors que la
 *     liste venait d'être réordonnée) : l'écart est maintenant remis à zéro d'un coup quand le glisser se termine.
 *  4. Le défilement automatique (voir l'écran) a une zone plus petite et une vitesse progressive.
 *
 * CORRECTIF (la piste « disparaît » quand on la pousse trop loin en haut / en bas, des trous restent et l'ordre n'est pas enregistré) :
 *  CAUSE : pendant le défilement automatique, l'EMPLACEMENT d'origine de la ligne tenue sort de l'écran (seule sa translation la garde
 *  sous le doigt). La LazyColumn détruit alors la ligne ; le geste de la poignée est annulé SANS appeler ni onDragEnd ni onDragCancel :
 *  l'état restait « en cours de glisser » pour toujours (autres lignes écartées = trous) et le déplacement n'était jamais enregistré.
 *  1. La ligne tenue est ÉPINGLÉE (LocalPinnableContainer) : la liste la garde composée même hors écran, le geste va donc à son terme.
 *  2. Filet de sécurité : si la poignée disparaissait malgré tout en plein glisser, l'état est remis à zéro et l'écran prévenu (journal).
 */
@Stable
class PlaylistReorderState {
    /** Index de la ligne tenue, -1 si aucun glisser en cours. */
    var fromIndex by mutableIntStateOf(-1)
        private set

    /** Décalage vertical (px) de la ligne tenue par rapport à son emplacement d'origine (défilement automatique inclus). */
    var offsetY by mutableFloatStateOf(0f)
        private set

    /** Hauteur d'une ligne (px), mesurée sur les lignes affichées (toutes identiques). */
    var itemHeightPx by mutableFloatStateOf(0f)

    /** Nombre de lignes de la liste affichée (borne l'index cible). */
    var count by mutableIntStateOf(0)

    val isDragging: Boolean get() = fromIndex >= 0

    /** Index où la ligne tombera si on la relâche maintenant. */
    val toIndex: Int
        get() {
            if (!isDragging || itemHeightPx <= 0f) return fromIndex
            return (fromIndex + (offsetY / itemHeightPx).roundToInt()).coerceIn(0, (count - 1).coerceAtLeast(0))
        }

    fun start(index: Int) { fromIndex = index; offsetY = 0f }

    fun dragBy(deltaPx: Float) { offsetY += deltaPx }

    /** Fin du geste : (de, vers) si la piste a vraiment changé de place, sinon null. */
    fun finish(): Pair<Int, Int>? {
        val from = fromIndex
        val to = toIndex
        reset()
        return if (from >= 0 && from != to) from to to else null
    }

    fun cancel() = reset()

    private fun reset() { fromIndex = -1; offsetY = 0f }

    /** Décalage (px) d'une ligne qui N'est PAS celle tenue : elle s'écarte d'une hauteur pour faire de la place. */
    internal fun shiftOf(index: Int): Float {
        if (!isDragging || index == fromIndex) return 0f
        val to = toIndex
        return when {
            fromIndex < to && index in (fromIndex + 1)..to -> -itemHeightPx
            fromIndex > to && index in to until fromIndex  -> itemHeightPx
            else -> 0f
        }
    }
}

@Composable
fun rememberPlaylistReorderState(): PlaylistReorderState = remember { PlaylistReorderState() }

/**
 * Apparence d'une ligne pendant la réorganisation : la ligne tenue suit le doigt (fond + ombre, au-dessus des autres),
 * les autres s'écartent en douceur. Sans glisser en cours, ne change rien à la ligne.
 */
@Composable
fun Modifier.reorderRow(state: PlaylistReorderState, index: Int): Modifier {
    // Valeurs dérivées : ne notifient que lorsqu'elles CHANGENT (ligne tenue / écart cible), pas à chaque pixel du glisser.
    val held by remember(state, index) { derivedStateOf { state.fromIndex == index } }
    val shiftTarget by remember(state, index) { derivedStateOf { state.shiftOf(index) } }
    val shiftAnimated by animateFloatAsState(targetValue = shiftTarget, animationSpec = tween(150), label = "playlistReorderShift")
    val heldBackground = MaterialTheme.colorScheme.surfaceVariant
    val shadowPx = with(LocalDensity.current) { 8.dp.toPx() }
    // Épinglage : tant que la ligne est tenue, la liste ne doit JAMAIS la détruire (même si son emplacement sort de l'écran).
    val pinnable = LocalPinnableContainer.current
    DisposableEffect(held, pinnable) {
        val handle = if (held) pinnable?.pin() else null
        onDispose { handle?.release() }
    }
    return this
        .onSizeChanged { state.itemHeightPx = it.height.toFloat() }
        .zIndex(if (held) 1f else 0f)
        .graphicsLayer {
            // Lu pendant le dessin (pas pendant la composition) : le mouvement ne recompose rien.
            translationY = when {
                held             -> state.offsetY
                state.isDragging -> shiftAnimated
                else             -> 0f          // glisser terminé : retour immédiat, la liste vient d'être réordonnée
            }
            shadowElevation = if (held) shadowPx else 0f
            clip = false                         // surtout PAS de rognage : la ligne quitte son emplacement d'origine
        }
        .then(if (held) Modifier.background(heldBackground) else Modifier)   // après la couche : le fond suit la ligne
}

/**
 * Poignée « ≡ » : faire glisser verticalement pour déplacer la piste. Absorbe aussi les simples appuis (sans effet),
 * pour qu'un appui sur la poignée ne lance pas la lecture de la piste ni ne démarre une sélection.
 *
 * @param onDrop            appelé au relâchement avec (index d'origine, index d'arrivée) si la piste a changé de place.
 * @param onReleasedInPlace appelé si la piste est relâchée à son emplacement d'origine (rien à enregistrer).
 * @param onCancelled       appelé si le geste est interrompu par le système.
 */
@Composable
fun PlaylistReorderHandle(
    state: PlaylistReorderState,
    index: Int,
    onDragStarted: () -> Unit,
    onDrop: (from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
    onReleasedInPlace: () -> Unit = {},
    onCancelled: () -> Unit = {},
) {
    // Le geste reste actif tant que [index] ne change pas : on relit toujours les derniers callbacks (liste à jour).
    val currentOnDrop by rememberUpdatedState(onDrop)
    val currentOnDragStarted by rememberUpdatedState(onDragStarted)
    val currentOnReleasedInPlace by rememberUpdatedState(onReleasedInPlace)
    val currentOnCancelled by rememberUpdatedState(onCancelled)
    // Filet de sécurité : poignée détruite en plein glisser (ne devrait plus arriver grâce à l'épinglage) → on ne reste pas bloqué.
    DisposableEffect(index) {
        onDispose {
            if (state.fromIndex == index) {
                state.cancel()
                currentOnCancelled()
            }
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(40.dp)
            .pointerInput(index) {
                detectVerticalDragGestures(
                    onDragStart = { state.start(index); currentOnDragStarted() },
                    onVerticalDrag = { change, dragAmount -> change.consume(); state.dragBy(dragAmount) },
                    onDragEnd = {
                        val moved = state.finish()
                        if (moved != null) currentOnDrop(moved.first, moved.second) else currentOnReleasedInPlace()
                    },
                    onDragCancel = { state.cancel(); currentOnCancelled() },
                )
            }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
    ) {
        Icon(
            imageVector        = Icons.Rounded.DragHandle,
            contentDescription = stringResource(R.string.playlist_reorder_handle_cd),
            tint               = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}