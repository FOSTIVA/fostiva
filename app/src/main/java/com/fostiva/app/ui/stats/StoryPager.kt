package com.fostiva.app.ui.stats

import android.graphics.Bitmap
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.stats.catalog.StatCardContent
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Fostiva — Page Statistiques : mode Story, séquence narrative fixe (voir §1/2 du
 * cahier des charges). Navigation par tap gauche/droite comme les stories
 * classiques — pas de swipe requis en plus (les deux fonctionnent grâce à
 * HorizontalPager, le tap est un raccourci superposé).
 */
@Composable
fun StoryPager(
    cards: List<StatCardContent>,
    onCardShown: (String) -> Unit,
    /** Reçoit la CAPTURE de la carte affichée (ce que voit l'utilisateur, ni plus ni moins) — voir StatsViewModel.shareCapturedCard. */
    onShareCaptured: (StatCardContent, Bitmap) -> Unit,
    onShareError: (String) -> Unit,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    /** cardId -> morceau dont la pochette illustre la carte (voir StatsViewModel.assignStoryArtwork). */
    artworkByCardId: Map<String, Song> = emptyMap(),
) {
    if (cards.isEmpty()) return
    // CORRECTIF (voir discussion — "toujours la même combinaison de couleurs à
    // chaque ouverture") : la seed de palette était basée uniquement sur l'index
    // de la carte (déterministe, donc identique à chaque session). Un décalage
    // aléatoire tiré une fois par ouverture d'écran fait varier la combinaison
    // d'une session à l'autre, tout en restant stable pendant qu'on navigue
    // dans CETTE session (on ne veut pas qu'une carte change de couleur si on
    // revient dessus en swipant en arrière).
    val sessionOffset = remember { Random.nextInt(1000) }
    val pagerState = rememberPagerState(pageCount = { cards.size })
    val scope = rememberCoroutineScopeCompat()

    // Une couche de capture par page : le partage enregistre EXACTEMENT ce que la page affiche (fond,
    // icône, pochette, texte) — plus de redessin séparé qui pouvait différer de l'écran (légende
    // raccourcie, texte différent). Voir StatsViewModel.shareCapturedCard.
    val captureLayers = remember { HashMap<Int, GraphicsLayer>() }
    var sharing by remember { mutableStateOf(false) }

    LaunchedEffect(pagerState.currentPage) {
        onCardShown(cards[pagerState.currentPage].id)
    }

    Box(modifier = modifier.fillMaxSize()) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
            val layer = rememberGraphicsLayer()
            DisposableEffect(page, layer) {
                captureLayers[page] = layer
                onDispose { if (captureLayers[page] === layer) captureLayers.remove(page) }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        layer.record { this@drawWithContent.drawContent() }
                        drawLayer(layer)
                    },
            ) {
                StoryStatCard(
                    content = cards[page],
                    paletteSeed = page + sessionOffset,
                    modifier = Modifier.fillMaxSize(),
                    artworkSong = artworkByCardId[cards[page].id],
                )
            }
        }

        // Zones de tap invisibles gauche/droite — voir StoryPager (raccourci superposé au swipe).
        // CORRECTIF : taper à droite sur la dernière carte bascule vers le Dashboard
        // au lieu de ne rien faire (voir discussion).
        Row(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .pointerInput(pagerState.currentPage) {
                        detectTapGestures {
                            if (pagerState.currentPage > 0) {
                                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                            }
                        }
                    },
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .pointerInput(pagerState.currentPage) {
                        detectTapGestures {
                            if (pagerState.currentPage < cards.size - 1) {
                                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                            } else {
                                onFinished()
                            }
                        }
                    },
            )
        }

        // Indicateurs de progression façon story, en haut.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            cards.forEachIndexed { index, _ ->
                val progress = when {
                    index < pagerState.currentPage -> 1f
                    index == pagerState.currentPage -> 1f
                    else -> 0f
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .weight(1f)
                        .height(3.dp)
                        .padding(horizontal = 1.dp),
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.25f),
                    strokeCap = StrokeCap.Round,
                )
            }
        }

        IconButton(
            onClick = {
                if (sharing) return@IconButton
                val page = pagerState.currentPage
                val layer = captureLayers[page]
                if (layer == null) {
                    onShareError("Story : aucune couche de capture pour la page $page")
                    return@IconButton
                }
                sharing = true
                scope.launch {
                    try {
                        val bitmap = layer.toImageBitmap().asAndroidBitmap()
                        onShareCaptured(cards[page], bitmap)
                    } catch (e: Exception) {
                        onShareError("Story : capture de la page $page impossible : ${e.message}")
                    } finally {
                        sharing = false
                    }
                }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(24.dp),
        ) {
            if (sharing) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(4.dp).size(24.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = stringResource(R.string.stats_share_this),
                    tint = Color.White,
                )
            }
        }
    }
}

@Composable
private fun rememberCoroutineScopeCompat() = androidx.compose.runtime.rememberCoroutineScope()