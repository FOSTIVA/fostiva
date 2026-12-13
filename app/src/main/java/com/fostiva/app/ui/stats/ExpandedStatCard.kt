package com.fostiva.app.ui.stats

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.stats.catalog.PatchTile
import com.fostiva.app.dj.stats.catalog.StatCardContent
import com.fostiva.app.dj.stats.catalog.StatChart
import com.fostiva.app.dj.stats.catalog.StatNarrative
import com.fostiva.app.dj.stats.catalog.StatNarrator
import com.fostiva.app.dj.stats.catalog.StoryPalettes
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Demande d'ouverture en plein écran : le cadre touché, sa position à l'écran, et l'instant de l'animation de fond. */
data class ExpandedCardRequest(
    val tile: PatchTile,
    val boundsInWindow: Rect,
    val clockStart: Float,
)

/**
 * Fostiva — Page Statistiques : un cadre du patchwork agrandi en plein écran (comme une carte de
 * Story, mais SANS suite). L'animation part de la position exacte du cadre touché et l'agrandit
 * jusqu'à l'écran entier ; la fermeture fait le chemin inverse. Boutons : quitter (haut gauche)
 * et partager (bas droite) — hors de la zone capturée.
 *
 * Partage : la zone « fond + contenu » est enregistrée dans un GraphicsLayer (API Compose 1.7+) et
 * convertie en bitmap, donc l'image partagée est LA MÊME composition que celle vue à l'écran
 * (fond animé figé à cet instant, icône, pochette, graphe, texte). Le logo y est ajouté ensuite
 * par ShareImageComposer.shareCaptured, dans la zone basse laissée libre ici.
 */
@Composable
fun ExpandedStatOverlay(
    request: ExpandedCardRequest,
    onClosed: () -> Unit,
    onShare: (StatCardContent, Bitmap) -> Unit,
    onShareError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tile = request.tile
    val content = tile.card.content
    val narrateContext = LocalContext.current
    val narrative = remember(content, narrateContext) { StatNarrator.narrate(narrateContext, content) }
    val accent = remember(tile.seed) { StoryPalettes.paletteFor(tile.seed).primary }
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val clock = rememberPatchworkClock(running = true, startAt = request.clockStart)
    val captureLayer = rememberGraphicsLayer()
    val density = LocalDensity.current

    LaunchedEffect(Unit) { progress.animateTo(1f, tween(durationMillis = 380, easing = FastOutSlowInEasing)) }

    fun requestClose() {
        if (closing) return
        closing = true
        scope.launch {
            progress.animateTo(0f, tween(durationMillis = 300, easing = FastOutSlowInEasing))
            onClosed()
        }
    }

    BackHandler(enabled = true) { requestClose() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow() }
            // Le plein écran CONSOMME tous les appuis : sans ça, un appui sur une zone vide (ou pendant
            // l'animation d'ouverture/fermeture) traversait jusqu'au cadre du patchwork situé dessous et
            // en ouvrait un autre à la place (visible dans les logs : plusieurs « carte ouverte » d'affilée
            // sans « carte fermée »).
            .pointerInput(Unit) { detectTapGestures(onTap = {}) },
    ) {
        val fullW = constraints.maxWidth.toFloat()
        val fullH = constraints.maxHeight.toFloat()
        val p = progress.value
        val b = request.boundsInWindow
        val left = lerp(b.left - origin.x, 0f, p)
        val top = lerp(b.top - origin.y, 0f, p)
        val width = lerp(b.width, fullW, p)
        val height = lerp(b.height, fullH, p)
        val corner = with(density) { lerp(PATCH_TILE_CORNER.toPx(), 0f, p).toDp() }

        Box(
            modifier = Modifier
                .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                .size(width = with(density) { width.toDp() }, height = with(density) { height.toDp() })
                .clip(RoundedCornerShape(corner)),
        ) {
            // ── Zone capturée pour le partage : fond + contenu (sans les boutons) ──
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        captureLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(captureLayer)
                    },
            ) {
                PatchworkBackground(seed = tile.seed, clock = clock, modifier = Modifier.fillMaxSize())
                StatFullCardContent(
                    content = content,
                    narrative = narrative,
                    accent = accent,
                    chart = tile.chart,
                    cover = tile.cover,
                    coverIsOwn = tile.coverIsOwn,
                    alpha = p,
                )
            }

            // ── Boutons (hors capture) ──
            IconButton(
                onClick = { requestClose() },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPaddingAlways() // bouton ✕ : marge système lue directement (voir StatsScreen)
                    .padding(8.dp)
                    .graphicsLayer { alpha = p },
            ) {
                Box(modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape)) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.stats_exit_fullscreen),
                        tint = Color.White,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }

            IconButton(
                onClick = {
                    if (sharing || closing) return@IconButton
                    sharing = true
                    scope.launch {
                        try {
                            val bitmap = captureLayer.toImageBitmap().asAndroidBitmap()
                            onShare(content, bitmap)
                        } catch (e: Exception) {
                            onShareError("capture du plein écran impossible : ${e.message}")
                        } finally {
                            sharing = false
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(20.dp)
                    .graphicsLayer { alpha = p },
            ) {
                Box(modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape)) {
                    if (sharing) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(12.dp).size(24.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = stringResource(R.string.action_share),
                            tint = Color.White,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * COMPOSITION UNIQUE d'une carte en grand : icône liée à la stat, graphe OU pochette, titre, phrase
 * d'histoire. Utilisée à l'IDENTIQUE par le plein écran du Dashboard (ExpandedStatOverlay) ET par la
 * Story (StoryStatCard) : ce que l'utilisateur voit — et donc ce qui est capturé puis partagé — a
 * toujours la même mise en page, quel que soit le mode.
 *
 * Marges : 64 dp en haut (barre de progression de la Story / bouton quitter du plein écran) et
 * ≈120 dp + barre de navigation en bas (bouton partager) ; cette zone basse reste VIDE — l'image
 * partagée y reçoit le logo (voir ShareImageComposer.shareCaptured).
 */
@Composable
internal fun StatFullCardContent(
    content: StatCardContent,
    narrative: StatNarrative,
    accent: Color,
    chart: StatChart?,
    cover: Song?,
    coverIsOwn: Boolean,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(start = 28.dp, end = 28.dp, top = 64.dp, bottom = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        IconBadge(icon = iconFor(content), size = 68.dp)
        Spacer(modifier = Modifier.height(24.dp))

        // Visuel (graphe OU pochette) : il prend la place qui RESTE une fois le texte posé — jamais
        // l'inverse. CORRECTIF (Story) : avec une pochette + sa légende + un titre sur 2 lignes, la hauteur
        // totale dépassait l'écran ; la Colonne donnait alors au titre ce qui restait (moins d'une ligne) :
        // 2e ligne coupée, jambages des lettres rognés, texte du bas absent. Ici le titre et la phrase sont
        // mesurés en premier (poids nul) ; le visuel (weight, fill = false) se réduit si besoin, et disparaît
        // s'il ne reste plus assez de place pour qu'il reste lisible.
        if (chart != null || cover != null) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                contentAlignment = Alignment.Center,
            ) {
                val availableHeight = maxHeight
                if (chart != null) {
                    val preferred = when (chart) {
                        is StatChart.Bars -> 190.dp
                        is StatChart.Ring -> 210.dp
                        is StatChart.DualBars -> 140.dp
                    }
                    val chartHeight = minOf(preferred, availableHeight)
                    if (chartHeight >= minChartHeightDp(chart).dp) {
                        StatChartView(
                            chart = chart,
                            compact = false,
                            modifier = Modifier.fillMaxWidth().height(chartHeight),
                        )
                    }
                } else if (cover != null) {
                    val captionReserve = if (coverIsOwn) 0.dp else 28.dp
                    val side = minOf(maxWidth * 0.58f, availableHeight - captionReserve)
                    if (side >= 72.dp) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            StatCover(
                                song = cover,
                                accent = accent,
                                modifier = Modifier.size(side),
                                corner = 22.dp,
                                highRes = true,
                            )
                            if (!coverIsOwn) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = if (cover.artist.isBlank()) cover.title else "${cover.title} · ${cover.artist}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.7f),
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }

        Text(
            text = narrative.title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.ExtraBold,
            color = Color.White,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = narrative.body,
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White.copy(alpha = 0.88f),
            textAlign = TextAlign.Center,
        )
    }
}