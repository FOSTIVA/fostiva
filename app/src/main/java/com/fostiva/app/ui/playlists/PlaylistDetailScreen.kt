package com.fostiva.app.ui.playlists

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.fostiva.app.R
import com.fostiva.app.i18n.playlistDisplayName
import com.fostiva.app.i18n.quantityString
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.ui.audio.AudioSortSheet
import com.fostiva.app.ui.audio.FostivaSortIcon
import com.fostiva.app.ui.audio.GroupMenuHost
import com.fostiva.app.ui.audio.GroupRequest
import com.fostiva.app.ui.audio.LocalUiLog
import com.fostiva.app.ui.audio.SelectionTopBar
import com.fostiva.app.ui.audio.SongActions
import com.fostiva.app.ui.audio.SongContextMenu
import com.fostiva.app.ui.audio.SongListItem
import com.fostiva.app.ui.audio.rememberSelectionState
import com.fostiva.app.ui.audio.selectionLabel
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.util.AudioSort
import com.fostiva.app.util.AudioSortKey
import com.fostiva.app.util.AudioTab
import com.fostiva.app.util.DurationFormatter
import com.fostiva.app.util.rememberArtworkReloadGeneration
import com.fostiva.app.viewmodel.AudioViewModel
import com.fostiva.app.viewmodel.PlaylistViewModel
import com.fostiva.app.viewmodel.ThemeViewModel
import com.fostiva.app.viewmodel.PlayerViewModel

/**
 * Écran de détail d'une playlist.
 *
 * Style identique à AlbumDetailScreen :
 *  - En-tête avec artwork flouté en arrière-plan
 *  - Nom + stats (nombre de pistes, durée totale)
 *  - Boutons Lecture et Aléatoire
 *  - Liste de pistes avec SongListItem + menu contextuel (⋮)
 *  - Menu contextuel complet (file, playlists, infos, partage)
 *
 * NOUVEAU — TRI (voir discussion — tri dans une playlist) : bouton [FostivaSortIcon] à droite du titre,
 * qui ouvre le même panneau que la page Audio ([AudioSortSheet], avec en plus « Ordre de la playlist »,
 * critère par défaut : rien ne bouge tant qu'on ne trie pas). Le tri ne change QUE l'affichage et l'ordre
 * de lecture lancé d'ici (Lecture, tap sur une piste) — l'ordre enregistré de la playlist reste intact.
 * Pochette, nombre de pistes et durée viennent de l'ordre d'origine : trier ne change donc pas la pochette.
 *
 * NOUVEAU — SÉLECTION MULTIPLE (comme la page Audio / Album / Artiste) :
 *  appui prolongé sur une piste = début de sélection (barre [SelectionTopBar] à la place de la barre du haut,
 *  pastilles à droite des pistes) ; ⋮ de la barre = [GroupMenuHost] (file, playlist, favoris, partage,
 *  infos, modifier les métadonnées) ; retour système = annule la sélection. Les callbacks file/playlist/
 *  favoris/partage sont regroupés dans [SongActions] (le sélecteur de playlist est le sélecteur GLOBAL de
 *  FostivaApp : plus de sélecteur local ici).
 *  Chaque action est écrite dans le fichier de logs commun (catégorie UI) via [LocalUiLog].
 *
 * NOUVEAU — ORDRE PAR GLISSER-DÉPOSER : avec le tri « Ordre de la playlist », chaque piste a une poignée « ≡ » ; la faire
 * glisser déplace la piste (les autres s'écartent, la liste défile seule près des bords). Au relâchement le nouvel ordre
 * est ENREGISTRÉ (colonne `position`) : il devient l'ordre de la playlist, retrouvé à la réouverture et utilisé par
 * « Lecture ». Avec un autre tri, les poignées sont masquées et une note explique comment réorganiser (voir
 * [PlaylistReorderState]).
 *
 * NOUVEAU — TOUT SÉLECTIONNER : bouton à côté du tri (même icône que dans la barre de sélection de la page Audio) qui
 * coche toutes les pistes de la playlist d'un coup ; la barre de sélection propose aussi « tout sélectionner » tant que
 * tout n'est pas déjà coché.
 *
 * NOUVEAU — Glissé d'une piste vers la droite = « Ajouter à la file de lecture » (voir [SongListItem]).
 *
 * @param playlistId    ID de la playlist à afficher.
 * @param playlistName  Nom de la playlist (pour le titre de la TopAppBar).
 * @param onBack        Retour à l'écran playlists.
 * @param actions       Actions file / playlist / favoris / partage pour 1..n chansons.
 * @param onGoToArtist  Va à la page de l'artiste de la chanson.
 * @param onGoToAlbum   Va à la page de l'album de la chanson.
 * @param onShowInfo    Infos complètes d'une chanson.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlistId  : Long,
    playlistName: String,
    onBack      : () -> Unit,
    actions     : SongActions,
    onShowInfo  : (Song) -> Unit  = {},
    onGoToArtist: (Song) -> Unit  = {},
    onGoToAlbum : (Song) -> Unit  = {},
    audioViewModel  : AudioViewModel   = hiltViewModel(),
    playerViewModel : PlayerViewModel  = hiltViewModel(),
    playlistViewModel: PlaylistViewModel = hiltViewModel(),
    themeViewModel   : ThemeViewModel    = hiltViewModel(),
) {
    // Charger les chansons de la playlist
    LaunchedEffect(playlistId) {
        playlistViewModel.selectPlaylist(playlistId)
    }

    // [songs] = pistes dans l'ordre AFFICHÉ (tri choisi) ; [playlistSongs] = ordre d'origine (pochette, stats).
    val songs         by playlistViewModel.sortedSongsForSelectedPlaylist.collectAsState()
    val playlistSongs by playlistViewModel.songsForSelectedPlaylist.collectAsState()
    val sorts         by playlistViewModel.sorts.collectAsState()
    val currentSort   = sorts[playlistId] ?: AudioSort.PLAYLIST_DEFAULT
    var showSort      by remember { mutableStateOf(false) }

    // NOUVEAU — réorganisation par glisser-déposer (actif seulement avec le tri « Ordre de la playlist », hors sélection).
    val listState = rememberLazyListState()
    val reorder = rememberPlaylistReorderState()
    var pendingOrder by remember { mutableStateOf<List<Song>?>(null) }
    val shownSongs = pendingOrder ?: songs
    SideEffect { reorder.count = shownSongs.size }
    // L'ordre affiché provisoirement (le temps que la base confirme) est abandonné dès que la base émet la liste DANS CE MÊME ORDRE
    // (une émission sans rapport, arrivée avant l'écriture, ne doit pas faire « sauter » la liste en arrière) ; délai de sécurité 4 s.
    LaunchedEffect(songs) {
        val pending = pendingOrder
        if (pending != null && pending.map { it.id } == songs.map { it.id }) pendingOrder = null
    }
    LaunchedEffect(pendingOrder) { if (pendingOrder != null) { delay(4_000); pendingOrder = null } }
    val currentSong by audioViewModel.currentSong.collectAsState()
    val favouriteIds by audioViewModel.favouriteIds.collectAsState()

    // Menu contextuel (⋮ d'une piste)
    var menuSong    by remember { mutableStateOf<Song?>(null) }
    val menuSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    // NOUVEAU — sélection multiple + menu d'actions de groupe
    val selectionResources = androidx.compose.ui.platform.LocalContext.current.resources
    val selection = rememberSelectionState("Playlist")
    var groupRequest by remember { mutableStateOf<GroupRequest?>(null) }
    val log = LocalUiLog.current
    val canReorder = currentSort == AudioSort.PLAYLIST_DEFAULT && !selection.isActive && songs.size > 1

    // Défilement automatique pendant un glisser près du bord haut/bas ; la ligne tenue reste sous le doigt.
    // Zone d'environ une ligne et demie le long de chaque bord de la partie VISIBLE (hors marges du Scaffold), vitesse
    // progressive (plus on s'enfonce dans la zone, plus ça défile) ; rien ne défile quand la liste est déjà au bout.
    LaunchedEffect(reorder.isDragging) {
        if (!reorder.isDragging) log("Playlist", "glisser-déposer terminé — état remis à zéro (aucune ligne tenue, aucun trou), playlist « $playlistName »")
        var lastDirection = 0
        while (reorder.isDragging) {
            withFrameNanos { }
            val info = listState.layoutInfo
            // La ligne tenue peut être hors écran (épinglée, voir PlaylistReorder) : sa position est donc DÉDUITE d'une ligne
            // visible (lignes de même hauteur ; l'en-tête est l'élément 0 de la liste, la piste n° i est l'élément i + 1).
            val ref = info.visibleItemsInfo.firstOrNull { it.index >= 1 }
            var direction = 0
            if (ref != null && reorder.itemHeightPx > 0f) {
                val rowH = reorder.itemHeightPx
                val heldOffset = ref.offset + (reorder.fromIndex + 1 - ref.index) * rowH
                val zone = rowH * 1.5f
                val visibleTop = (info.viewportStartOffset + info.beforeContentPadding).toFloat()
                val visibleBottom = (info.viewportEndOffset - info.afterContentPadding).toFloat()
                val top = heldOffset + reorder.offsetY
                val bottom = top + rowH
                val step = when {
                    top < visibleTop + zone ->
                        -AUTO_SCROLL_MAX_PX * ((visibleTop + zone - top) / zone).coerceIn(0.1f, 1f)
                    bottom > visibleBottom - zone ->
                        AUTO_SCROLL_MAX_PX * ((bottom - (visibleBottom - zone)) / zone).coerceIn(0.1f, 1f)
                    else -> 0f
                }
                if (step != 0f) {
                    val consumed = listState.scrollBy(step)
                    if (consumed != 0f) { reorder.dragBy(consumed); direction = if (step < 0f) -1 else 1 }
                }
            }
            if (direction != lastDirection) {
                if (direction != 0) log("Playlist", "glisser-déposer : défilement automatique vers le ${if (direction < 0) "haut" else "bas"}")
                lastDirection = direction
            }
        }
    }

    // Fond d'écran personnalisé : la pochette floutée de l'en-tête (et son dégradé, qui finit sur une couleur de fond
    // transparente quand un fond perso est posé → coupure nette) disparaît ; les textes passent alors à la couleur du thème.
    val wallpaperPath by themeViewModel.wallpaperPath.collectAsState()
    val hasWallpaper  = wallpaperPath != null
    val headerColor   = if (hasWallpaper) MaterialTheme.colorScheme.onBackground else Color.White
    LaunchedEffect(playlistId, hasWallpaper) {
        log("Playlist", "en-tête « $playlistName » : " +
                if (hasWallpaper) "fond perso actif → pochette floutée masquée, textes couleur du thème"
                else "pas de fond perso → pochette floutée affichée")
    }

    // Artwork de la première chanson pour le fond
    val coverArtwork = playlistSongs.firstOrNull()?.artworkPath

    // NOUVEAU — tirer vers le bas = recharger les pochettes de la playlist (comme la page Audio). La génération change à chaque
    // rechargement : elle est dans la clé de cache des images d'en-tête (les vignettes de pistes la lisent déjà, voir SongListItem).
    val isRefreshingArtwork by playlistViewModel.isRefreshingArtwork.collectAsState()
    val reloadGen = rememberArtworkReloadGeneration()
    val pullState = rememberPullToRefreshState()

    // Durée totale
    val totalDurationMs = playlistSongs.sumOf { it.durationMs }

    Scaffold(
        topBar = {
            if (selection.isActive) {
                // NOUVEAU — la barre de sélection remplace la barre du haut tant qu'une sélection existe.
                SelectionTopBar(
                    state = selection,
                    modifier = Modifier.statusBarsPadding(),
                    onSelectAll = if (selection.count < songs.size) {
                        {
                            log("Playlist", "« tout sélectionner » (barre de sélection) — playlist « $playlistName », ${songs.size} titre(s)")
                            selection.selectAll(songs)
                        }
                    } else null,
                    onOpenActions = {
                        log("Playlist", "menu d'actions sur la sélection (${selection.count}) — playlist « $playlistName »")
                        groupRequest = GroupRequest(
                            title = selectionLabel(selectionResources, selection.count),
                            songs = selection.songs,
                            onActionDone = { selection.clear("action effectuée") },
                        )
                    },
                )
            } else TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                            tint = headerColor,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                modifier = Modifier.statusBarsPadding(),
            )
        },
        containerColor = Color.Transparent,
    ) { innerPadding ->

        Box(modifier = Modifier.fillMaxSize()) {

            if (!hasWallpaper) {
                // ── Fond artwork flouté ───────────────────────────────────────────
                if (coverArtwork != null) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(coverArtwork)
                            .memoryCacheKey("playlist_bg_${playlistSongs.firstOrNull()?.id}_${playlistSongs.firstOrNull()?.lastModifiedAt}_r$reloadGen")
                            .diskCacheKey("playlist_bg_${playlistSongs.firstOrNull()?.id}_${playlistSongs.firstOrNull()?.lastModifiedAt}_r$reloadGen")
                            .crossfade(true)
                            .build(),
                        contentDescription = null,
                        contentScale       = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp)
                            .blur(radius = 32.dp),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                }

                // Dégradé vers le bas
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.4f),
                                    MaterialTheme.colorScheme.background,
                                )
                            )
                        )
                )
            }

            PullToRefreshBox(
                isRefreshing = isRefreshingArtwork,
                onRefresh    = {
                    log("Playlist", "geste « tirer vers le bas » — playlist « $playlistName » : rechargement des pochettes de ${playlistSongs.size} titre(s)")
                    playlistViewModel.refreshArtwork()
                },
                state        = pullState,
                modifier     = Modifier.fillMaxSize(),
                // Indicateur placé SOUS la barre du haut (transparente) : sans ce décalage il serait caché derrière elle.
                indicator    = {
                    PullToRefreshDefaults.Indicator(
                        state        = pullState,
                        isRefreshing = isRefreshingArtwork,
                        modifier     = Modifier.align(Alignment.TopCenter).padding(top = innerPadding.calculateTopPadding()),
                    )
                },
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Transparent),
                    contentPadding = innerPadding,
                ) {

                    // ── En-tête ───────────────────────────────────────────────────
                    item {
                        Column(
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                        ) {
                            // Artwork carré centré
                            if (coverArtwork != null) {
                                AsyncImage(
                                    model = ImageRequest.Builder(LocalContext.current)
                                        .data(coverArtwork)
                                        // clé liée à lastModifiedAt : se renouvelle quand la pochette est modifiée
                                        .memoryCacheKey("artwork_${playlistSongs.firstOrNull()?.id}_${playlistSongs.firstOrNull()?.lastModifiedAt}_r$reloadGen")
                                        .diskCacheKey("artwork_${playlistSongs.firstOrNull()?.id}_${playlistSongs.firstOrNull()?.lastModifiedAt}_r$reloadGen")
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = null,
                                    contentScale       = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(160.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .align(Alignment.CenterHorizontally),
                                )
                                Spacer(Modifier.height(20.dp))
                            }

                            // Titre + bouton Trier « en face », à droite.
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text       = playlistDisplayName(playlistName),
                                    style      = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    color      = headerColor,
                                    modifier   = Modifier.weight(1f),
                                )
                                // NOUVEAU — « tout sélectionner » à côté du tri : coche toutes les pistes d'un coup.
                                if (songs.isNotEmpty() && !selection.isActive) {
                                    IconButton(onClick = {
                                        log("Playlist", "bouton « tout sélectionner » touché — playlist « $playlistName », ${songs.size} titre(s)")
                                        selection.selectAll(songs)
                                    }) {
                                        Icon(
                                            imageVector        = Icons.Rounded.SelectAll,
                                            contentDescription = stringResource(R.string.selection_select_all_cd),
                                            tint               = headerColor,
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    log("Playlist", "bouton Trier touché — playlist « $playlistName », tri actuel : ${currentSort.key} ${if (currentSort.descending) "décroissant" else "croissant"}")
                                    showSort = true
                                }) {
                                    Icon(
                                        imageVector        = FostivaSortIcon,
                                        contentDescription = stringResource(R.string.audio_sort_button_cd),
                                        // Accent de marque quand l'ordre n'est plus celui de la playlist.
                                        tint = if (currentSort == AudioSort.PLAYLIST_DEFAULT) headerColor else BrandPrimary,
                                    )
                                }
                            }
                            Text(
                                text  = quantityString(R.plurals.count_tracks, songs.size, songs.size) +
                                        if (totalDurationMs > 0) " · ${DurationFormatter.format(totalDurationMs)}" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = headerColor.copy(alpha = 0.75f),
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            // Les poignées de réorganisation n'existent qu'avec l'ordre de la playlist : on l'explique.
                            if (currentSort != AudioSort.PLAYLIST_DEFAULT && songs.size > 1) {
                                Text(
                                    text  = stringResource(R.string.playlist_reorder_needs_order, stringResource(R.string.sort_playlist_order)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = headerColor.copy(alpha = 0.6f),
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }

                            Spacer(Modifier.height(20.dp))

                            // Boutons Lecture + Aléatoire
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ExtendedFloatingActionButton(
                                    text             = { Text(stringResource(R.string.action_play)) },
                                    icon             = { Icon(Icons.Rounded.PlayArrow, null) },
                                    onClick          = {
                                        if (songs.isNotEmpty())
                                            audioViewModel.playSong(songs.first(), songs, curated = true)
                                    },
                                    containerColor   = BrandPrimary,
                                    contentColor     = Color.Black,
                                    elevation        = FloatingActionButtonDefaults.loweredElevation(),
                                    modifier         = Modifier.weight(1f),
                                )
                                Spacer(Modifier.size(12.dp))
                                ExtendedFloatingActionButton(
                                    text           = { Text(stringResource(R.string.playlist_detail_shuffle)) },
                                    icon           = { Icon(Icons.Rounded.Shuffle, null) },
                                    onClick        = {
                                        if (songs.isNotEmpty()) {
                                            playerViewModel.playSongs(songs, 0, ShuffleMode.ON, curated = true)
                                        }
                                    },
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor   = MaterialTheme.colorScheme.onSurfaceVariant,
                                    elevation      = FloatingActionButtonDefaults.loweredElevation(),
                                    modifier       = Modifier.weight(1f),
                                )
                            }

                            Spacer(Modifier.height(8.dp))
                        }
                    }

                    // ── Liste des pistes ──────────────────────────────────────────
                    itemsIndexed(shownSongs, key = { _, s -> s.id }) { index, song ->
                        SongListItem(
                            modifier  = Modifier.reorderRow(reorder, index),
                            song      = song,
                            isPlaying = currentSong?.id == song.id,
                            onClick   = {
                                if (selection.isActive) selection.toggle(song)
                                else audioViewModel.playSong(song, songs, curated = true)
                            },
                            onMoreClick   = { menuSong = song },
                            onLongClick   = { selection.toggle(song) },
                            selectionMode = selection.isActive,
                            selected      = selection.isSelected(song.id),
                            // Poignée de réorganisation (elle remplace le ⋮ seul : on remet donc le ⋮ à côté).
                            trailingContent = if (canReorder) {
                                {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = { menuSong = song }) {
                                            Icon(
                                                imageVector        = Icons.Rounded.MoreVert,
                                                contentDescription = stringResource(R.string.action_more_options),
                                                tint               = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        PlaylistReorderHandle(
                                            state = reorder,
                                            index = index,
                                            onDragStarted = {
                                                log("Playlist", "glisser-déposer : début sur « ${song.displayTitle.take(40)} » (position $index) — playlist « $playlistName »")
                                            },
                                            onReleasedInPlace = {
                                                log("Playlist", "glisser-déposer : « ${song.displayTitle.take(40)} » relâché à sa place (aucun changement d'ordre) — playlist « $playlistName »")
                                            },
                                            onCancelled = {
                                                log("Playlist", "glisser-déposer : geste INTERROMPU par le système sur « ${song.displayTitle.take(40)} » — playlist « $playlistName » (ordre inchangé)")
                                            },
                                            onDrop = { from, to ->
                                                val list = shownSongs.toMutableList()
                                                val moved = list.removeAt(from)
                                                list.add(to, moved)
                                                pendingOrder = list
                                                log("Playlist", "glisser-déposer : « ${moved.displayTitle.take(40)} »(${moved.id}) position $from → $to — playlist « $playlistName » : enregistrement du nouvel ordre")
                                                playlistViewModel.saveOrder(playlistId, list.map { it.id }, moved.id, from, to)
                                            },
                                        )
                                    }
                                }
                            } else null,
                        )
                    }

                    item { Spacer(Modifier.height(120.dp)) }
                }
            }
        }
    }

    // ── Tri ───────────────────────────────────────────────────────────────────
    if (showSort) {
        AudioSortSheet(
            tab          = AudioTab.PLAYLIST,
            sort         = currentSort,
            onSortChange = { playlistViewModel.setSort(playlistId, it) },
            onDismiss    = { showSort = false },
        )
    }

    // ── Menu contextuel piste ─────────────────────────────────────────────────
    menuSong?.let { song ->
        SongContextMenu(
            song              = song,
            sheetState        = menuSheetState,
            isFavourite       = song.id in favouriteIds,
            onDismiss         = {
                scope.launch { menuSheetState.hide() }.invokeOnCompletion { menuSong = null }
            },
            onAddToQueue      = { actions.onAddToQueue(listOf(song)) },
            onAddToPlaylist   = { actions.onAddToPlaylist(listOf(song)) },
            onToggleFavourite = { actions.onSetFavourite(listOf(song), song.id !in favouriteIds) },
            onGoToArtist      = { onGoToArtist(song) },
            onGoToAlbum       = { onGoToAlbum(song) },
            onShare           = { actions.onShare(listOf(song)) },
            onShowInfo        = { onShowInfo(song) },
            onRemoveFromPlaylist = {
                log("Playlist", "retrait de '${song.displayTitle.take(40)}'(${song.id}) de la playlist « $playlistName »")
                playlistViewModel.removeSongFromPlaylist(playlistId, song.id)
            },
        )
    }

    // ── Menu d'actions de groupe (sélection) ──────────────────────────────────
    GroupMenuHost(
        request      = groupRequest,
        actions      = actions,
        favouriteIds = favouriteIds,
        onClose      = { groupRequest = null },
        onRemoveFromPlaylist = { removed ->
            log("Playlist", "retrait de ${removed.size} titre(s) de la playlist « $playlistName » : ${removed.take(15).joinToString(",") { it.id.toString() }}")
            removed.forEach { playlistViewModel.removeSongFromPlaylist(playlistId, it.id) }
        },
    )
}

/** Vitesse MAXIMALE du défilement automatique pendant un glisser près d'un bord (px par image, ≈ 1 000 px/s). */
private const val AUTO_SCROLL_MAX_PX = 16f