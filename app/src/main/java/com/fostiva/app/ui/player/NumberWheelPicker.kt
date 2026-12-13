package com.fostiva.app.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Fostiva — Molette verticale de nombres (heures, minutes ET dizaines/unités du nombre de morceaux du minuteur).
 *
 * ════════════════════════════════════════════════════════════════════
 * FONCTIONNEMENT
 * ════════════════════════════════════════════════════════════════════
 *
 * - [visibleItems] lignes visibles (impair), celle du MILIEU est la valeur sélectionnée.
 * - Pour pouvoir amener la 1re et la dernière valeur au milieu SANS dépendre de la sémantique de
 *   `contentPadding` (ambiguë avec le snap), la liste est encadrée de lignes VIDES ("blanches") :
 *   [visibleItems]/2 au début et à la fin. L'index « liste » d'une ligne vide + marge = l'index
 *   réel de la valeur centrée, donc `firstVisibleItemIndex` (+ arrondi du décalage) suffit.
 * - Aimantation (snap) sur les lignes + léger retour haptique à chaque ligne franchie.
 * - Les lignes s'estompent et rétrécissent avec la distance au centre (effet « molette »),
 *   calculé dans `graphicsLayer {}` (phase de dessin → aucune recomposition pendant le défilement).
 * - [onValueChange] n'est appelée qu'une fois la molette IMMOBILE (pas à chaque ligne traversée) :
 *   l'état parent et les logs ne sont pas inondés pendant un défilement rapide.
 * - Changer [value] de l'extérieur (ex. bouton rapide « 30 min ») fait défiler la molette jusqu'à elle.
 * - Toucher une ligne la ramène au centre.
 *
 * @param range      plage de valeurs (ex. 0..23 pour les heures, 0..59 pour les minutes)
 * @param formatter  texte affiché pour une valeur (par défaut sur 2 chiffres : "05")
 * @param textStyle  style des chiffres (null = displayMedium, comme avant) ; plus petit pour les molettes compactes
 */
@Composable
fun NumberWheelPicker(
    value: Int,
    range: IntRange,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 88.dp,
    itemHeight: Dp = 46.dp,
    visibleItems: Int = 5,
    formatter: (Int) -> String = { it.toString().padStart(2, '0') },
    textStyle: TextStyle? = null,
) {
    require(visibleItems % 2 == 1) { "visibleItems doit être impair" }

    val count = range.last - range.first + 1
    val padding = visibleItems / 2
    val itemHeightPx = with(LocalDensity.current) { itemHeight.toPx() }
    val initialIndex = (value - range.first).coerceIn(0, count - 1)

    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val snapFling = rememberSnapFlingBehavior(lazyListState = listState)
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentOnValueChange by rememberUpdatedState(onValueChange)

    // Index (0-based dans la plage) de la valeur actuellement au centre — arrondi au plus proche.
    fun centeredIndex(): Int {
        val fraction = listState.firstVisibleItemScrollOffset / itemHeightPx
        return (listState.firstVisibleItemIndex + fraction.roundToInt()).coerceIn(0, count - 1)
    }

    // 1) Molette → parent : seulement quand elle est immobile, et seulement si la valeur change.
    LaunchedEffect(listState, range) {
        snapshotFlow { if (listState.isScrollInProgress) -1 else centeredIndex() }
            .filter { it >= 0 }
            .distinctUntilChanged()
            .drop(1) // la 1re émission = la valeur initiale, déjà connue du parent
            .collect { currentOnValueChange(range.first + it) }
    }

    // 2) Retour haptique à chaque ligne franchie pendant le défilement.
    LaunchedEffect(listState) {
        snapshotFlow { centeredIndex() }
            .distinctUntilChanged()
            .drop(1)
            .collect { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    }

    // 3) Parent → molette : si la valeur change de l'extérieur, on y fait défiler la molette.
    LaunchedEffect(value, range) {
        val target = (value - range.first).coerceIn(0, count - 1)
        if (!listState.isScrollInProgress && centeredIndex() != target) {
            listState.animateScrollToItem(target)
        }
    }

    LazyColumn(
        state = listState,
        flingBehavior = snapFling,
        modifier = modifier
            .width(width)
            .height(itemHeight * visibleItems),
    ) {
        items(count + padding * 2) { listIndex ->
            val realIndex = listIndex - padding
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(itemHeight)
                    .graphicsLayer {
                        // Distance (en lignes, fractionnaire) entre cette ligne et le centre de la molette.
                        val centerFloat = listState.firstVisibleItemIndex +
                                listState.firstVisibleItemScrollOffset / itemHeightPx
                        val distance = abs(realIndex - centerFloat)
                        alpha = (1f - distance * 0.38f).coerceIn(0.12f, 1f)
                        val scale = 1f - 0.08f * distance.coerceAtMost(2f)
                        scaleX = scale
                        scaleY = scale
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = realIndex in 0 until count,
                    ) {
                        scope.launch { listState.animateScrollToItem(realIndex) }
                    },
            ) {
                if (realIndex in 0 until count) {
                    Text(
                        text = formatter(range.first + realIndex),
                        style = (textStyle ?: MaterialTheme.typography.displayMedium).copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                    )
                }
            }
        }
    }
}