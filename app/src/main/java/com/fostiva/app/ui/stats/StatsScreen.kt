package com.fostiva.app.ui.stats

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.fostiva.app.ui.theme.StatsCanvasSelected
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.dj.stats.StatsViewModel
import com.fostiva.app.ui.audio.LocalUiLog
import com.fostiva.app.ui.background.LocalHasCustomWallpaper
import com.fostiva.app.ui.background.solidBackground

/**
 * Fostiva — Page Statistiques : point d'entrée UI, accessible depuis le bouton en
 * haut à gauche de l'écran Lecture (voir PlayerScreen). Deux modes : Story
 * (narration séquentielle plein écran) et Dashboard (liste classée, consultable
 * librement) — voir §26 du cahier des charges pour la distinction de ton entre
 * les deux ("story = explosion contrôlée", "dashboard = discipline").
 */
@Composable
fun StatsScreen(
    onClose: () -> Unit,
    viewModel: StatsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val density = LocalDensity.current
    var mode by remember { mutableIntStateOf(0) } // 0 = Story, 1 = Dashboard

    // CORRECTIF (voir discussion — "je voudrais que les stats se recalculent
    // chaque fois qu'on rentre dans les stats, pas juste au lancement de l'app") :
    // StatsScreen est un simple overlay conditionnel (if (showStats) {...}) sans
    // route de navigation dédiée, donc hiltViewModel() récupère l'instance liée
    // à l'Activité entière — elle ne se recrée JAMAIS, et son init{} (retiré côté
    // StatsViewModel) ne se redéclenche donc pas aux ouvertures suivantes. On
    // force explicitement un rechargement à CHAQUE entrée en composition de cet
    // écran (donc à chaque fois qu'on l'ouvre, showStats passant à true).
    LaunchedEffect(Unit) {
        viewModel.load()
    }

    // CORRECTIF (voir discussion — "les boutons mois/semaine/année se
    // retrouvent sous le calque") : la barre du haut flotte désormais par-dessus
    // le contenu (zIndex) pour ne jamais être mangée par un fond animé, mais il
    // faut alors explicitement réserver SA hauteur réelle en haut du contenu —
    // sinon celui-ci démarre à y=0 et se retrouve caché dessous. On mesure la
    // hauteur effective de la barre (statusBar + son propre contenu) et on
    // l'applique en padding au contenu.
    var topBarHeightPx by remember { mutableIntStateOf(0) }

    // ── Dashboard patchwork : état propre à ce mode ─────────────────────────
    val isDashboard = uiState.hasEnoughHistory && mode == 1
    // Cadre actuellement ouvert en plein écran (null = patchwork visible). Géré ICI, et non dans
    // DashboardFeed, pour que le plein écran recouvre aussi la barre du haut.
    var expanded by remember { mutableStateOf<ExpandedCardRequest?>(null) }
    // Horloge d'animation des fonds du patchwork — à l'arrêt sous le plein écran (rien n'est visible).
    val feedClock = rememberPatchworkClock(running = isDashboard && expanded == null)

    LaunchedEffect(mode, uiState.hasEnoughHistory) {
        if (uiState.hasEnoughHistory) viewModel.logScreenMode(mode)
    }

    // Fond blanc cassé en Dashboard : icônes de la barre d'état FONCÉES (sinon invisibles en thème
    // sombre) ; claires dès que le plein écran coloré est ouvert ou en mode Story. Restaure l'état précédent à la sortie.
    val view = LocalView.current
    val isExpanded = expanded != null
    DisposableEffect(isDashboard, isExpanded) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previous = controller?.isAppearanceLightStatusBars
        controller?.isAppearanceLightStatusBars = isDashboard && !isExpanded
        onDispose {
            if (controller != null && previous != null) controller.isAppearanceLightStatusBars = previous
        }
    }

    // En Dashboard, les composants Material (puces, boutons segmentés) sont sur fond clair : on
    // leur donne un schéma clair quel que soit le thème de l'app, sinon leur texte est invisible.
    //
    // CORRECTIF « panneau transparent » : avec un fond d'écran personnalisé, colorScheme.background est transparent.
    // Cette page s'ouvre PAR-DESSUS la page Lecture (overlay) : elle laissait voir les boutons de la page en dessous
    // (écran vide, barre du haut, mode Story). Son fond de base est donc forcé OPAQUE ; le Dashboard garde son propre
    // fond (PatchworkColors.Background) et la Story ses fonds animés.
    val hasWallpaper = LocalHasCustomWallpaper.current
    val baseScheme = MaterialTheme.colorScheme.copy(background = solidBackground())
    val uiLog = LocalUiLog.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    LaunchedEffect(Unit) {
        uiLog("Statistiques", "panneau plein écran ouvert : fond OPAQUE " +
                "(fond d'écran personnalisé ${if (hasWallpaper) "actif — masqué derrière la page" else "absent"})")
        uiLog("Statistiques", "barre du haut (✕ + Story/Tableau de bord) décalée sous la barre d'état : ${statusBarTop.value.toInt()} dp " +
                "(marge système lue directement : le parent FostivaApp la déclare déjà « consommée » pour la page Lecture)")
    }
    val screenScheme = if (isDashboard) {
        lightColorScheme(
            primary = PatchworkColors.Ink,
            onPrimary = PatchworkColors.Background,
            background = PatchworkColors.Background,
            onBackground = PatchworkColors.Ink,
            surface = PatchworkColors.Background,
            onSurface = PatchworkColors.Ink,
            onSurfaceVariant = PatchworkColors.Ink.copy(alpha = 0.7f),
            secondaryContainer = StatsCanvasSelected,
            onSecondaryContainer = PatchworkColors.Ink,
            outline = PatchworkColors.Ink.copy(alpha = 0.35f),
            outlineVariant = PatchworkColors.Ink.copy(alpha = 0.2f),
        )
    } else baseScheme

    // Pochettes haute résolution pour les grandes cartes (Story, plein écran, partage) — voir HighResArtwork.
    val highResLoader: suspend (com.fostiva.app.data.model.Song) -> String? = remember(viewModel) { viewModel::highResArtworkPath }

    CompositionLocalProvider(LocalHighResArtwork provides highResLoader) {
        MaterialTheme(colorScheme = screenScheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = if (isDashboard) PatchworkColors.Background else MaterialTheme.colorScheme.background,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(0f)
                            .padding(top = with(density) { topBarHeightPx.toDp() }),
                    ) {
                        when {
                            uiState.isLoading && uiState.storyCards.isEmpty() && uiState.dashboardCards.isEmpty() -> {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            }

                            !uiState.hasEnoughHistory -> {
                                Box(
                                    modifier = Modifier.fillMaxSize().padding(32.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = stringResource(R.string.stats_empty_title),
                                            style = MaterialTheme.typography.headlineSmall,
                                            textAlign = TextAlign.Center,
                                        )
                                        Text(
                                            text = stringResource(R.string.stats_empty_text),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(top = 8.dp),
                                        )
                                    }
                                }
                            }

                            mode == 0 -> StoryPager(
                                cards = uiState.storyCards,
                                onCardShown = viewModel::markCardShown,
                                onShareCaptured = { content, bitmap -> viewModel.shareCapturedCard(context, content, bitmap, source = "story") },
                                onShareError = viewModel::logShareError,
                                onFinished = { mode = 1 },
                                artworkByCardId = uiState.storyArtwork,
                                modifier = Modifier.fillMaxSize(),
                            )

                            else -> DashboardFeed(
                                selectedPeriod = uiState.selectedPeriod,
                                onPeriodSelected = viewModel::selectPeriod,
                                modules = uiState.dashboardModules,
                                clock = feedClock,
                                onCardShown = viewModel::markCardShown,
                                onOpenCard = { tile, bounds ->
                                    viewModel.logCardOpened(tile)
                                    expanded = ExpandedCardRequest(tile = tile, boundsInWindow = bounds, clockStart = feedClock.timeSec)
                                },
                                onLoadMore = viewModel::loadMoreDashboard,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    // Barre du haut — TOUJOURS au-dessus (zIndex + fond QUASI OPAQUE) pour ne
                    // jamais être "mangée" visuellement par le fond animé de la Story. En
                    // Dashboard il n'y a PAS de fond animé derrière : on suit alors le thème
                    // de l'app (clair/sombre) au lieu de forcer du noir, qui casse l'esthétique
                    // (voir discussion — "on devrait avoir du blanc comme les autres écrans").
                    // Sa hauteur réelle est mesurée puis réservée dans le contenu ci-dessus.
                    val isStoryVisible = uiState.hasEnoughHistory && mode == 0
                    val barBackground = when {
                        isStoryVisible -> Color.Black.copy(alpha = 0.92f)
                        isDashboard -> PatchworkColors.Background
                        else -> MaterialTheme.colorScheme.background
                    }
                    val barContentColor = when {
                        isStoryVisible -> Color.White
                        isDashboard -> PatchworkColors.Ink
                        else -> MaterialTheme.colorScheme.onBackground
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .zIndex(1f)
                            .onGloballyPositioned { topBarHeightPx = it.size.height }
                            .background(barBackground)
                            .statusBarsPaddingAlways()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        IconButton(onClick = onClose) {
                            if (isStoryVisible) {
                                // Fond sombre à la Story uniquement — cercle nécessaire pour
                                // rester lisible au-dessus des couleurs animées.
                                Box(
                                    modifier = Modifier
                                        .background(Color.Black.copy(alpha = 0.6f), androidx.compose.foundation.shape.CircleShape),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.action_close),
                                        tint = Color.White,
                                        modifier = Modifier.padding(6.dp),
                                    )
                                }
                            } else {
                                Icon(imageVector = Icons.Filled.Close, contentDescription = stringResource(R.string.action_close), tint = barContentColor)
                            }
                        }

                        if (uiState.hasEnoughHistory) {
                            // CORRECTIF — « Tableau de bord » et « Story » ont toujours la même taille (une ligne, même largeur,
                            // même hauteur, dans toutes les langues) : voir StatsModeSwitch.
                            StatsModeSwitch(
                                labels = listOf(stringResource(R.string.stats_tab_story), stringResource(R.string.stats_tab_dashboard)),
                                selectedIndex = mode,
                                onSelect = { mode = it },
                                onLog = { uiLog("Statistiques", it) },
                            )
                        }

                        Box(modifier = Modifier.padding(end = 8.dp)) {} // équilibre visuel avec le bouton fermer
                    }

                    // Plein écran d'un cadre du patchwork — au-dessus de TOUT, barre du haut comprise.
                    expanded?.let { request ->
                        ExpandedStatOverlay(
                            request = request,
                            onClosed = {
                                viewModel.logCardClosed(request.tile.card.content.id)
                                expanded = null
                            },
                            onShare = { content, bitmap -> viewModel.shareCapturedCard(context, content, bitmap, source = "dashboard plein écran") },
                            onShareError = viewModel::logShareError,
                            modifier = Modifier.zIndex(2f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Marge haute = hauteur RÉELLE de la barre d'état, même si un parent l'a déjà « consommée ».
 *
 * CORRECTIF (page Statistiques) : FostivaApp déclare la marge du haut comme consommée ([consumeWindowInsets]) pour que le fond de
 * la page Lecture monte jusqu'en haut de l'écran. [androidx.compose.foundation.layout.statusBarsPadding] soustrait ce qui est
 * consommé : dans la page Statistiques (ouverte depuis la page Lecture) il renvoyait donc 0 et les boutons passaient sous la
 * barre de notification. On lit ici la valeur système brute. Le fond de la page Lecture, lui, n'est pas touché.
 */
@androidx.compose.runtime.Composable
internal fun Modifier.statusBarsPaddingAlways(): Modifier =
    this.padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())

/** Remonte les ContextWrapper (Hilt, thèmes…) jusqu'à l'Activity hôte — nécessaire pour piloter la barre d'état. */
private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}