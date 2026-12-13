package com.fostiva.app.ui.audio

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fostiva.app.ui.theme.BrandPrimary
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Fostiva — Scrollbar alphabétique
 *
 * Barre de défilement rapide affichée à droite de la liste.
 * Pendant le glissement, un indicateur (rectangle arrondi + triangle)
 * affiche la lettre courante à gauche du thumb.
 *
 * FIX DÉCALAGE D'UNE LETTRE :
 * L'ancienne version calculait l'index avec (fraction * letters.size).roundToInt()
 * qui donnait un résultat décalé car roundToInt() arrondit 0.5 → 1.
 * Exemple : pour L (index 11 sur 20 lettres) → fraction = 0.55 → roundToInt() = 11
 * mais la liste avait déjà scrollé à 11.5 → affichait lettre 12 (M).
 *
 * CORRECTION : utiliser (fraction * (letters.size - 1)).toInt() (troncature)
 * plutôt que roundToInt(), ce qui donne l'index exact sans arrondi supérieur.
 *
 * @param listState         State de la LazyColumn parente.
 * @param letters           Liste triée des lettres disponibles.
 * @param onLetterSelected  Appelé quand le doigt glisse sur une nouvelle lettre.
 */
@Composable
fun BoxScope.AlphaScrollBar(
    listState       : LazyListState,
    letters         : List<Char>,
    onLetterSelected: (Char) -> Unit,
    modifier        : Modifier = Modifier,
    thumbWidth      : Dp = 18.dp,
) {
    if (letters.isEmpty()) return

    val scope   = rememberCoroutineScope()
    val density = LocalDensity.current

    var isDragging    by remember { mutableStateOf(false) }
    var thumbFraction by remember { mutableFloatStateOf(0f) }
    var currentLetter by remember { mutableStateOf(letters.first()) }
    var showIndicator by remember { mutableStateOf(false) }
    var barHeightPx   by remember { mutableFloatStateOf(0f) }

    // Masquer l'indicateur après 700ms sans drag
    LaunchedEffect(isDragging) {
        if (!isDragging && showIndicator) {
            delay(700)
            showIndicator = false
        }
    }

    // Synchroniser le thumb quand la liste scrolle (sans drag)
    val scrollFraction by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            if (info.totalItemsCount == 0) return@derivedStateOf 0f
            val firstIndex = listState.firstVisibleItemIndex
            firstIndex.toFloat() / (info.totalItemsCount - 1).coerceAtLeast(1).toFloat()
        }
    }
    LaunchedEffect(scrollFraction) {
        if (!isDragging) thumbFraction = scrollFraction
    }

    Box(
        modifier = modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(thumbWidth + 44.dp) // espace pour l'indicateur
            .padding(end = 4.dp),
    ) {
        // ── Barre ──────────────────────────────────────────────────────────
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(thumbWidth)
                .clip(RoundedCornerShape(thumbWidth / 2))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                .onGloballyPositioned { barHeightPx = it.size.height.toFloat() }
                .pointerInput(letters) {
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            isDragging    = true
                            showIndicator = true
                            val fraction  = (offset.y / barHeightPx).coerceIn(0f, 1f)
                            thumbFraction = fraction
                            // FIX : toInt() au lieu de roundToInt() pour éviter le décalage
                            val idx = (fraction * (letters.size - 1)).toInt()
                                .coerceIn(0, letters.size - 1)
                            currentLetter = letters[idx]
                            onLetterSelected(currentLetter)
                        },
                        onDragEnd    = { isDragging = false },
                        onDragCancel = { isDragging = false },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            val fraction  = (change.position.y / barHeightPx).coerceIn(0f, 1f)
                            thumbFraction = fraction
                            // FIX : toInt() au lieu de roundToInt()
                            val idx = (fraction * (letters.size - 1)).toInt()
                                .coerceIn(0, letters.size - 1)
                            val letter = letters[idx]
                            if (letter != currentLetter) {
                                currentLetter = letter
                                onLetterSelected(letter)
                            }
                        },
                    )
                },
        ) {
            // Thumb (pastille indiquant la position)
            val thumbHeightDp = 24.dp
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset {
                        val thumbH  = with(density) { thumbHeightDp.toPx() }
                        val offsetPx = (thumbFraction * (barHeightPx - thumbH))
                            .roundToInt().coerceAtLeast(0)
                        IntOffset(0, offsetPx)
                    }
                    .size(width = thumbWidth, height = thumbHeightDp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (isDragging) BrandPrimary
                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                    ),
            )
        }

        // ── Indicateur lettre (bulle à gauche) ─────────────────────────────
        if (showIndicator) {
            val thumbHeightDp = 24.dp
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset {
                        val thumbH   = with(density) { thumbHeightDp.toPx() }
                        val offsetPx = (thumbFraction * (barHeightPx - thumbH))
                            .roundToInt().coerceAtLeast(0)
                        IntOffset(0, offsetPx)
                    },
            ) {
                LetterBubble(letter = currentLetter)
            }
        }
    }
}

@Composable
private fun LetterBubble(letter: Char) {
    Box(contentAlignment = Alignment.CenterStart) {
        // Rectangle arrondi
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(BrandPrimary)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text       = letter.toString(),
                color      = Color.White,
                fontSize   = 16.sp,
                fontWeight = FontWeight.Bold,
                lineHeight  = 18.sp,
            )
        }
        // Triangle pointant vers la droite (vers la barre)
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .offset(x = 6.dp)
                .size(width = 7.dp, height = 12.dp)
                .clip(TriangleRightShape)
                .background(BrandPrimary),
        )
    }
}

private val TriangleRightShape = object : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ) = androidx.compose.ui.graphics.Outline.Generic(
        path = androidx.compose.ui.graphics.Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, size.height / 2f)
            lineTo(0f, size.height)
            close()
        }
    )
}