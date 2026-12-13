package com.fostiva.app.ui.player

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SettingsInputComponent
import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.stringResource
import com.fostiva.app.R
import com.fostiva.app.share.ui.ShareOverlayController
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.fostiva.app.data.model.Song
import com.fostiva.app.ui.audio.SongActions
import com.fostiva.app.ui.audio.SongContextMenu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.fostiva.app.cast.LineInSong
import com.fostiva.app.ui.cast.CastPanel
import com.fostiva.app.data.model.BackgroundMode
import com.fostiva.app.ui.background.CustomWallpaperLayer
import com.fostiva.app.ui.background.NeutralCoverTile
import com.fostiva.app.ui.background.SceneBackdrop
import com.fostiva.app.ui.settings.SettingsPage
import com.fostiva.app.ui.background.SceneCoverTile
import com.fostiva.app.ui.background.ScenePalettes
import com.fostiva.app.ui.background.rememberSceneController
import com.fostiva.app.ui.stats.DynamicStoryBackground
import java.io.File
import com.fostiva.app.ui.theme.ArtworkPaletteExtractor
import com.fostiva.app.ui.theme.LocalArtworkPalette
import com.fostiva.app.viewmodel.PlayerUiViewModel
import com.fostiva.app.viewmodel.PlayerViewModel
import com.fostiva.app.viewmodel.SleepTimerViewModel

/**
 * Écran de lecture plein écran.
 *
 * CORRECTIONS v2 :
 *   1. Bouton QueueMusic dans PlayerControls déclenche showQueue = true.
 *      (v6 : le QueuePanel est désormais une feuille du bas standard — FostivaBottomSheet —, comme
 *      l'historique et les sorties réseau : fermeture par glissé vers le bas, contenu plafonné à 70 % de
 *      l'écran puis défilement dans la feuille.)
 *   2. Toast Smart Shuffle :
 *      - "Smart Shuffle disponible ✨" dès que l'analyse est prête
 *      - "DJ IA activé 🎧" lors du premier calcul de file DJ
 *   3. isSmartShuffleReady transmis à PlayerControls pour feedback visuel.
 *
 * AJOUT v4 — MODE « ENTRÉE EXTERNE » (entrée Aux d'un Sonos Port diffusée sur le réseau d'enceintes) :
 *   Quand l'état de lecture porte le morceau synthétique [LineInSong] (titre « Entrée externe appartenant au
 *   réseau d'enceintes », artiste = nom du Port), l'écran change de présentation :
 *   - fond = RUBANS COLORÉS animés, même moteur que les cartes de statistiques ([DynamicStoryBackground],
 *     graine stable par Port) ;
 *   - icône d'entrée à la place de la pochette, étiquette « EN DIRECT » à la place de la barre de progression ;
 *   - le partage du morceau est désactivé (rien à partager) ;
 *   - précédent / suivant / ±10 s / aléatoire / répétition n'ont aucun effet (ignorés par le service) ;
 *     ▶/⏸ mettent en pause / reprennent la diffusion de l'entrée sur Sonos.
 *   Le retour au mode normal est automatique (arrêt, groupe dissous, erreur).
 *
 * AJOUTS v3 :
 *   4. BARRE DU HAUT extraite dans [PlayerTopBar] (ordre G→D : Notube, transfert entre
 *      téléphones, espace, statistiques, enceintes réseau — placements dynamiques/symétriques).
 *      Le bouton Notube ouvre un disclaimer puis le navigateur (seul point hors-ligne de l'app).
 *   5. MINUTEUR D'ARRÊT : bouton sur la rangée du ♥ (voir PlayerControls/SleepTimerButton) +
 *      page [SleepTimerScreen] (overlay, comme la page Statistiques). L'état vit dans
 *      SleepTimerManager (singleton) car cet écran quitte la composition à chaque changement
 *      d'onglet (FostivaApp : `when (selectedTab)`).
 *   6. LOGS : chaque action de ces nouveaux éléments est écrite dans le fichier de log commun
 *      (catégories UI et TIMER) via PlayerUiViewModel / SleepTimerViewModel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    actions: SongActions,
    modifier: Modifier = Modifier,
    // Hauteur de la barre d'état : la page est dessinée plein écran (le fond monte jusqu'en haut), le contenu est décalé de cette hauteur.
    topInset: Dp = 0.dp,
    onGoToArtist: (Song) -> Unit = {},
    onGoToAlbum: (Song) -> Unit = {},
    onShowInfo: (Song) -> Unit = {},
    // AJOUT : ouvre une sous-page de Préférences (bouton « Ouvrir les préférences » de la note Outils externes).
    onOpenSettingsPage: (SettingsPage) -> Unit = {},
    viewModel: PlayerViewModel = hiltViewModel(),
    sleepTimerViewModel: SleepTimerViewModel = hiltViewModel(),
    uiViewModel: PlayerUiViewModel = hiltViewModel(),
) {
    val castSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current

    // ── State collecté depuis le ViewModel ────────────────────────────
    val currentSong              by viewModel.currentSong.collectAsState()
    val isPlaying                by viewModel.isPlaying.collectAsState()
    val positionMs               by viewModel.positionMs.collectAsState()
    val queue                    by viewModel.queue.collectAsState()
    val currentIndex             by viewModel.currentIndex.collectAsState()
    val shuffleMode              by viewModel.shuffleMode.collectAsState()
    val repeatMode               by viewModel.repeatMode.collectAsState()
    val isSmartShuffle           by viewModel.isDjModeSelected.collectAsState()
    // AJOUT (fonds) : mode de fond de la page Lecture (Préférences › Apparence), fond perso, tempo/énergie pour la scène
    val backgroundMode           by viewModel.backgroundMode.collectAsState()
    val wallpaperPath            by viewModel.wallpaperPath.collectAsState()
    val wallpaperVeil            by viewModel.wallpaperVeil.collectAsState()
    val wallpaperBlur            by viewModel.wallpaperBlur.collectAsState()
    val sceneTraits              by viewModel.sceneTraits.collectAsState()
    // AJOUT : faisceaux (spotlights) de la scène sans pochette — réglage Préférences › Apparence, désactivé par défaut.
    val showSpotlights           by viewModel.showSpotlights.collectAsState()
    val smartProposals           by viewModel.smartProposals.collectAsState()
    val toastMessage             by viewModel.smartShuffleToastMessage.collectAsState()
    // NOUVEAU — favoris (bouton ♥ sous ▶/⏸), même source que le menu ⋮
    // de la page Audio (voir PlayerViewModel.favouriteIds).
    val favouriteIds             by viewModel.favouriteIds.collectAsState()
    // NOUVEAU — minuteur d'arrêt (état porté par SleepTimerManager, pas par cet écran).
    val sleepTimerState          by sleepTimerViewModel.state.collectAsState()

    // Mode « entrée externe » (entrée Aux d'un Port Sonos) — voir LineInSong
    val isLineIn = LineInSong.isLineIn(currentSong)

    // ── État UI local ─────────────────────────────────────────────────
    var artworkPalette by remember { mutableStateOf(ArtworkPaletteExtractor.DefaultPalette) }

    // ── AJOUT (fonds) : quel fond pour CETTE chanson ? ────────────────────────
    //  DYNAMIC_FULL     : pochette floutée si elle existe, sinon scène « spotlights » animée
    //  DYNAMIC_ART_ONLY : pochette floutée si elle existe, sinon fond perso (ou noir)
    //  WALLPAPER_ONLY   : fond perso (ou noir) ; NONE : noir
    val artworkPath = currentSong?.artworkPath
    val hasArtwork = remember(artworkPath) {
        !artworkPath.isNullOrBlank() &&
                (artworkPath.startsWith("content:") || artworkPath.startsWith("http") || File(artworkPath).exists())
    }
    val showArtworkBackground = !isLineIn && hasArtwork &&
            (backgroundMode == BackgroundMode.DYNAMIC_FULL || backgroundMode == BackgroundMode.DYNAMIC_ART_ONLY)
    val wantScene = !isLineIn && !hasArtwork && backgroundMode == BackgroundMode.DYNAMIC_FULL
    val showWallpaper = !isLineIn && !showArtworkBackground && !wantScene && wallpaperPath != null &&
            (backgroundMode == BackgroundMode.DYNAMIC_ART_ONLY || backgroundMode == BackgroundMode.WALLPAPER_ONLY)
    val scene = if (wantScene) {
        rememberSceneController(
            seed = currentSong?.let { ScenePalettes.seedOf(it) } ?: 7L,
            traits = sceneTraits,
            playing = isPlaying,
            onLog = viewModel::logBackground,
        )
    } else null

    LaunchedEffect(currentSong?.id, backgroundMode, hasArtwork, wallpaperPath != null, isLineIn, showSpotlights) {
        val decision = when {
            isLineIn -> "rubans (entrée externe)"
            showArtworkBackground -> "pochette floutée"
            wantScene -> "scène animée (faisceaux ${if (showSpotlights) "affichés" else "masqués"})"
            showWallpaper -> "fond personnalisé"
            else -> "noir uni"
        }
        viewModel.logBackground(
            "Fond Lecture",
            "mode=${backgroundMode.name}, pochette=${if (hasArtwork) "oui" else "non"}, fond perso=${if (wallpaperPath != null) "oui" else "non"} → $decision",
        )
    }

    // La pochette fournit sa propre palette d'accent ; scène et fonds sans pochette fixent la leur.
    LaunchedEffect(scene?.accent, showArtworkBackground, isLineIn) {
        if (isLineIn) return@LaunchedEffect
        if (scene != null) artworkPalette = scene.accent
        else if (!showArtworkBackground) artworkPalette = ArtworkPaletteExtractor.DefaultPalette
    }
    // Journal : couleurs d'accent réellement appliquées au bouton ▶ et à la barre de progression (source, contraste, harmonie).
    LaunchedEffect(artworkPalette) {
        val source = when {
            isLineIn -> "rubans (entrée externe)"
            scene != null -> "scène animée"
            showArtworkBackground -> "pochette"
            else -> "défaut (rouge de la marque)"
        }
        viewModel.logBackground("Couleurs Lecture", "source=$source → ${ArtworkPaletteExtractor.describe(artworkPalette)}")
    }
    LaunchedEffect(topInset) {
        viewModel.logBackground("Fond Lecture", "fond dessiné plein écran, barre d'état comprise — contenu décalé de ${topInset.value.toInt()} dp")
    }
    var showQueue      by remember { mutableStateOf(false) }
    var showCast       by remember { mutableStateOf(false) }
    var showStats      by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    // NOUVEAU — menu ⋮ du morceau en cours (même menu que la page Audio, avec « Modifier les métadonnées »).
    var showSongMenu   by remember { mutableStateOf(false) }
    val songMenuState  = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val menuScope      = rememberCoroutineScope()

    // Smart Shuffle "ready" = des proposals existent ou la queue est non-vide
    // On considère le DJ prêt si la queue Smart a au moins quelques pistes analysées
    val isSmartShuffleReady = smartProposals.isNotEmpty() || queue.size > 1

    // ── Logs : ce qui est affiché dans la rangée du ♥ (icône ou durée) ──
    LaunchedEffect(sleepTimerState.isActive, sleepTimerState.hasTime, sleepTimerState.songsLeft != null) {
        uiViewModel.i(
            "SleepTimerButton",
            if (sleepTimerState.isActive) {
                "affichage → à la place de l'icône : " +
                        (if (sleepTimerState.hasTime) "durée restante « H:MM » (≈${sleepTimerState.remainingMinutes} min)" else "pas de critère durée") +
                        " / " +
                        (sleepTimerState.songsLeft?.let { "morceaux à suivre « $it♪ »" } ?: "pas de critère morceaux")
            } else {
                "affichage → icône minuteur (aucun minuteur en cours)"
            },
        )
    }

    LaunchedEffect(isLineIn) {
        uiViewModel.i(
            "LineIn",
            if (isLineIn) "mode entrée externe ACTIF — fond rubans, titre='${currentSong?.title}', artiste='${currentSong?.artist}'"
            else "mode normal (morceaux)",
        )
    }

    // ── Toast Smart Shuffle ───────────────────────────────────────────
    LaunchedEffect(toastMessage) {
        val msg = toastMessage
        if (msg != null) {
            Toast.makeText(context, msg.asString(context), Toast.LENGTH_SHORT).show()
            viewModel.consumeToast()
        }
    }

    // ── UI ────────────────────────────────────────────────────────────
    CompositionLocalProvider(LocalArtworkPalette provides artworkPalette) {
        Box(modifier = modifier.fillMaxSize()) {

            // 1. Fond : rubans colorés (entrée externe), sinon artwork flouté ou noir
            if (isLineIn) {
                DynamicStoryBackground(seed = LineInSong.seedFor(currentSong?.artist.orEmpty()))
            } else if (showArtworkBackground) {
                ArtworkBackground(
                    artworkUri         = currentSong?.artworkPath,
                    onPaletteExtracted = { artworkPalette = it },
                )
            } else if (scene != null) {
                SceneBackdrop(scene, showBeams = showSpotlights)
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black),
                )
                // Fond perso : voile NOIR ici (le texte de cette page est toujours blanc), au moins 35 %
                if (showWallpaper) {
                    CustomWallpaperLayer(
                        path = wallpaperPath!!,
                        veilColor = Color.Black,
                        veilAlpha = maxOf(wallpaperVeil, 0.35f),
                        blur = wallpaperBlur,
                    )
                }
            }

            // 2. Couche de contenu
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
            ) {
                Spacer(modifier = Modifier.height(56.dp + topInset))

                // Barre d'actions du haut (voir PlayerTopBar) :
                // [Notube] [Transfert] ···· [Statistiques] [Enceintes]
                PlayerTopBar(
                    accentColor    = artworkPalette.accent,
                    onOpenTransfer = {
                        uiViewModel.i("TopBar", "ouverture du partage (choix : titre en cours / application) — titre en cours : '${currentSong?.title}' (entrée ligne : $isLineIn)")
                        ShareOverlayController.openFromPlayer(currentSong.takeUnless { isLineIn })
                    },
                    onOpenStats    = { showStats = true },
                    onOpenCast     = { showCast = true },
                    onOpenExternalToolsSettings = { onOpenSettingsPage(SettingsPage.EXTERNAL_TOOLS) },
                    onLog          = uiViewModel::i,
                )

                Spacer(modifier = Modifier.weight(1f))

                // Artwork (entrée externe : icône d'entrée à la place de la pochette)
                if (isLineIn) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(200.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(alpha = 0.14f)),
                    ) {
                        Icon(
                            imageVector        = Icons.Rounded.SettingsInputComponent,
                            contentDescription = stringResource(R.string.player_external_input),
                            tint               = Color.White.copy(alpha = 0.92f),
                            modifier           = Modifier.size(96.dp),
                        )
                    }
                } else if (hasArtwork) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(currentSong?.artworkPath)
                            .crossfade(400)
                            .build(),
                        contentDescription = currentSong?.title,
                        contentScale       = ContentScale.Crop,
                        modifier           = Modifier
                            .size(200.dp)
                            .clip(RoundedCornerShape(16.dp)),
                    )
                } else if (scene != null) {
                    // AJOUT (fonds) : pas de pochette → ondes vues du dessus, même scène que le fond
                    SceneCoverTile(scene, Modifier.size(200.dp), corner = 16.dp)
                } else {
                    NeutralCoverTile(Modifier.size(200.dp), corner = 16.dp)
                }

                Spacer(modifier = Modifier.height(32.dp))

                // Titre + artiste + album
                Text(
                    text      = currentSong?.title ?: "–",
                    style     = if (isLineIn) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displayMedium,
                    color     = Color.White,
                    maxLines  = if (isLineIn) 3 else 2,
                    overflow  = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = buildString {
                        append(currentSong?.artist ?: "")
                        if (!currentSong?.album.isNullOrBlank()) append(" · ${currentSong?.album}")
                    },
                    style     = MaterialTheme.typography.bodyMedium,
                    color     = Color.White.copy(alpha = 0.7f),
                    maxLines  = 1,
                    overflow  = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(28.dp))

                // Barre de progression (entrée externe : flux continu → étiquette « EN DIRECT »)
                if (isLineIn) {
                    Text(
                        text      = stringResource(R.string.player_live_badge),
                        style     = MaterialTheme.typography.labelLarge,
                        color     = Color.White.copy(alpha = 0.85f),
                        textAlign = TextAlign.Center,
                        modifier  = Modifier.height(48.dp).padding(top = 14.dp),
                    )
                } else {
                    ProgressBar(
                        positionMs  = positionMs,
                        durationMs  = currentSong?.durationMs ?: 0L,
                        accentColor = artworkPalette.accent,
                        onSeek      = viewModel::seekTo,
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Contrôles de transport + bouton File
                PlayerControls(
                    isPlaying           = isPlaying,
                    shuffleMode         = shuffleMode,
                    repeatMode          = repeatMode,
                    accentColor         = artworkPalette.accent,
                    isFavourite         = currentSong?.let { it.id in favouriteIds } ?: false,
                    onPrevious          = viewModel::previous,
                    onSkipBackward      = { viewModel.skipBy(-10_000L) },
                    onPlayPause         = viewModel::togglePlayPause,
                    onSkipForward       = { viewModel.skipBy(10_000L) },
                    onNext              = viewModel::next,
                    onToggleFavourite   = viewModel::toggleCurrentSongFavourite,
                    onToggleShuffle     = viewModel::cycleShuffle,
                    onToggleRepeat      = viewModel::cycleRepeat,
                    // ← Ce callback ouvre le QueuePanel
                    onShowQueue         = { showQueue = true },
                    isSmartShuffleReady = isSmartShuffleReady,
                    // NOUVEAU — minuteur : durée restante (critère durée) et/ou morceaux à suivre (critère morceaux) ;
                    // null = critère absent ; les deux null = aucun minuteur (icône).
                    sleepTimerMinutes   = if (sleepTimerState.hasTime) sleepTimerState.remainingMinutes else null,
                    sleepTimerSongs     = sleepTimerState.songsLeft,
                    showSongMenu        = !isLineIn,
                    onOpenSongMenu      = {
                        uiViewModel.i("SongMenu", "bouton ⋮ de la page Lecture touché — morceau='${currentSong?.title}'(${currentSong?.id})")
                        showSongMenu = true
                    },
                    onOpenSleepTimer    = {
                        sleepTimerViewModel.logUi(
                            "Button",
                            "bouton minuteur touché — minuteur actif=${sleepTimerState.isActive}" +
                                    (if (sleepTimerState.isActive) " (morceaux à suivre=${sleepTimerState.songsLeft ?: "aucun critère"})" else ""),
                        )
                        showSleepTimer = true
                    },
                )

                Spacer(modifier = Modifier.weight(1f))
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // ── QueuePanel : feuille du bas (70 % de l'écran max, scrollable, fermeture par glissé) ──
    // Rendu HORS du Box principal pour garantir qu'il est au-dessus de tout.
    // Visible dès que showQueue = true (déclenché par bouton QueueMusic dans PlayerControls).
    if (showQueue) {
        QueuePanel(
            queue          = queue,
            smartProposals = if (isSmartShuffle) smartProposals else emptyList(),
            currentIndex   = currentIndex,
            isSmartShuffle = isSmartShuffle,
            onDismiss      = { showQueue = false },
            onPlayAt       = viewModel::playAt,
            onMoveItem     = viewModel::moveQueueItem,
            onRemoveItem   = viewModel::removeQueueItem,
            actions        = actions,
            favouriteIds   = favouriteIds,
            // Plusieurs lignes : on retire de la dernière à la première pour que les positions restantes ne bougent pas.
            onRemoveItems  = { indices -> indices.sortedDescending().forEach { viewModel.removeQueueItem(it) } },
        )
    }

    // ── Menu ⋮ du morceau en cours ─────────────────────────────────────────
    val menuSong = currentSong
    if (showSongMenu && menuSong != null && !isLineIn) {
        val closeMenu: () -> Unit = {
            menuScope.launch { songMenuState.hide() }.invokeOnCompletion { showSongMenu = false }
        }
        SongContextMenu(
            song              = menuSong,
            sheetState        = songMenuState,
            isFavourite       = menuSong.id in favouriteIds,
            onDismiss         = closeMenu,
            onAddToQueue      = { actions.onAddToQueue(listOf(menuSong)) },
            onAddToPlaylist   = { actions.onAddToPlaylist(listOf(menuSong)) },
            onToggleFavourite = { actions.onSetFavourite(listOf(menuSong), menuSong.id !in favouriteIds) },
            onGoToArtist      = { onGoToArtist(menuSong) },
            onGoToAlbum       = { onGoToAlbum(menuSong) },
            onShare           = { actions.onShare(listOf(menuSong)) },
            onShowInfo        = { onShowInfo(menuSong) },
        )
    }

    // ── CastPanel (bottom sheet) ──────────────────────────────────────
    if (showCast) {
        CastPanel(
            sheetState = castSheetState,
            onDismiss  = { showCast = false },
        )
    }

    // ── Page Statistiques (overlay plein écran) ────────────────────────
    if (showStats) {
        com.fostiva.app.ui.stats.StatsScreen(onClose = { showStats = false })
    }

    // ── Page Minuteur (overlay plein écran) ────────────────────────────
    // Après la page Statistiques : même principe (simple `if`, fermeture ✕ / retour système).
    // Démarrer un minuteur ferme la page → on retrouve l'écran Lecture avec le décompte discret.
    // Rouvrir la page pendant qu'un minuteur court affiche le temps restant + « Arrêter » ;
    // arrêter le minuteur NE ferme PAS la page : elle repasse d'elle-même en mode réglage
    // (molettes, « Démarrer », propositions) puisque isRunning redevient false.
    if (showSleepTimer) {
        SleepTimerScreen(
            accentColor             = artworkPalette.accent,
            isRunning               = sleepTimerState.isActive,
            runningRemainingMinutes = if (sleepTimerState.hasTime) sleepTimerState.remainingMinutes else null,
            runningSongsLeft        = sleepTimerState.songsLeft,
            onStart                 = { hours, minutes, songs, source ->
                sleepTimerViewModel.start(hours, minutes, songs, source)
                showSleepTimer = false
            },
            onCancelTimer           = {
                sleepTimerViewModel.cancel("bouton « Arrêter » de la page Minuteur")
                // La page reste ouverte : elle bascule en mode réglage (voir SleepTimerScreen).
            },
            onClose                 = { showSleepTimer = false },
            onLog                   = sleepTimerViewModel::logUi,
        )
    }
}