package com.fostiva.app.ui.audio

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.ui.tutorial.TutorialTarget
import com.fostiva.app.ui.tutorial.tutorialTarget
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.ui.background.LocalHasCustomWallpaper
import com.fostiva.app.util.AlbumEntry
import com.fostiva.app.util.ArtistEntry
import com.fostiva.app.util.AudioLibraryIndex
import com.fostiva.app.util.AudioSort
import com.fostiva.app.util.AudioTab
import com.fostiva.app.util.GenreEntry
import com.fostiva.app.util.Listing
import com.fostiva.app.util.TrackListing
import com.fostiva.app.viewmodel.AudioUiMemory
import com.fostiva.app.viewmodel.AudioViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** L'indicateur de recherche n'apparaît qu'après ce délai : une recherche rapide (cas courant) ne fait plus clignoter la barre. */
private const val SPINNER_DELAY_MS = 150L

/** Durée du fondu de la recherche au-dessus d'un fond d'écran personnalisé (voir [AudioScreen]). */
private const val SEARCH_FADE_MS = 220

private val SEARCH_PLACEHOLDERS = listOf(
    R.string.audio_search_tracks,
    R.string.audio_search_artists,
    R.string.audio_search_albums,
    R.string.audio_search_genres,
)

/**
 * Écran principal de l'onglet Audio.
 *
 * Structure :
 *  1. [SearchBar] — cherche DANS la sous-page affichée (pistes, artistes, albums ou genres).
 *     À droite, de gauche à droite : [croix ✕ si la barre est remplie, SINON bouton Trier ⇅] puis
 *     l'icône ⏱ qui ouvre [HistoryPanel] en bottom sheet. La croix et le bouton Trier occupent donc
 *     la MÊME position, à gauche de l'historique.
 *     Pendant une sélection multiple, la SearchBar est remplacée par [SelectionTopBar]
 *     (✕ annuler · N pistes sélectionnées · ⋮ actions).
 *  2. Ligne de sous-onglets défilable : Pistes · Artistes · Albums · Genres.
 *  3. Zone de contenu animée entre les quatre sous-onglets.
 *
 * ════════════════════════════════════════════════════════════════════
 * CHANGEMENTS (voir discussion — tri, recherche par sous-page, navigation)
 * ════════════════════════════════════════════════════════════════════
 * - BOUTON TRIER ([AudioSortSheet]) : alphabétique / récence / durée, croissant ou décroissant,
 *   un réglage par sous-page. Visible quand la barre est vide ; la croix prend sa place sinon.
 * - RECHERCHE PAR SOUS-PAGE : le ViewModel fournit une liste par sous-page (déjà filtrée, déjà
 *   triée). Pendant la saisie → classement par pertinence ; saisie quittée (même barre pleine) →
 *   tri choisi. Les résultats utilisent EXACTEMENT les mêmes composables que la sous-page sans
 *   recherche, y compris dans la zone de résultats de la SearchBar (avant : toujours des pistes).
 * - SOUS-PAGE DANS LA PILE DE NAVIGATION : [subTab] / [onSubTabChange] viennent de ui/FostivaApp.kt
 *   (avant : un état local perdu en ouvrant un artiste puis en revenant). Changer de sous-page vide la
 *   barre de recherche (fait par le ViewModel : [AudioViewModel.setActiveTab]).
 * - RETOUR EXACT : positions de défilement et genres dépliés gardés dans [AudioUiMemory], sous forme d'un INSTANTANÉ par
 *   entrée de la pile de navigation ([entryId]) : bouton retour = page retrouvée exactement ; arrivée par un bouton = page propre
 *   (genres repliés si le réglage « Replier automatiquement les genres » est activé).
 * - Indicateur de chargement différé de [SPINNER_DELAY_MS] ms (la recherche n'a plus de debounce).
 * - TIRER VERS LE BAS (toutes les sous-pages) : [PullToRefreshBox] → [AudioViewModel.refreshLibrary] relance l'analyse de la
 *   bibliothèque (comme dans les Préférences) ET recharge toutes les pochettes ; chaque étape est écrite dans le journal.
 *
 * - HISTORIQUE DE RECHERCHE : barre active ET vide → liste des 30 dernières recherches RÉUSSIES ([SearchHistoryList]) à la place
 *   de la sous-page, quelle que soit la sous-page ; elle disparaît dès qu'on tape. Une recherche est réussie quand elle mène à
 *   une chanson lancée, un artiste / album ouvert, un genre lu ou un ajout à la file (voir SearchHistory.kt). Réglage :
 *   Préférences › Apparence › Page Audio.
 * - TOUT SÉLECTIONNER (onglet Titres) : pendant une sélection, la barre propose un bouton qui coche toute la liste
 *   affichée (bibliothèque entière ou résultats de recherche) ; c'est la nouvelle façon de partager « toute la
 *   bibliothèque » (actions de groupe → Partager), l'ancien hub de partage n'ayant plus ce choix.
 *
 * @param onNavigateToPlayer    Appelé quand l'utilisateur lance une piste.
 * @param onNavigateToArtist    Navigation vers le détail artiste.
 * @param onNavigateToAlbum     Navigation vers le détail album (nom, artiste, artworkUri).
 * @param actions               File d'attente / playlist / favoris / partage (1..n chansons).
 * @param onShowInfo            Affiche les métadonnées d'une piste.
 * @param subTab                Sous-page affichée (voir [AudioTab]).
 * @param onSubTabChange        Demande de changement de sous-page (poussée sur la pile de navigation).
 * @param entryId               Identifiant unique de l'entrée de pile affichée (clé des instantanés de position).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioScreen(
    onNavigateToPlayer : () -> Unit,
    onNavigateToArtist : (String) -> Unit,
    onNavigateToAlbum  : (albumName: String, artistName: String, artworkUri: String?) -> Unit,
    actions            : SongActions,
    onShowInfo         : (Song) -> Unit,
    subTab             : Int,
    onSubTabChange     : (Int) -> Unit,
    entryId            : Long,
    modifier           : Modifier = Modifier,
    viewModel          : AudioViewModel = hiltViewModel(),
) {
    val historySheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val log = LocalUiLog.current

    // ── Collecte des StateFlows ───────────────────────────────────────────────
    val songs        by viewModel.songs.collectAsState()
    val tracks       by viewModel.trackListing.collectAsState()
    val artists      by viewModel.artistListing.collectAsState()
    val albums       by viewModel.albumListing.collectAsState()
    val genres       by viewModel.genreListing.collectAsState()
    val sorts        by viewModel.sorts.collectAsState()
    val currentSong  by viewModel.currentSong.collectAsState()
    val favouriteIds by viewModel.favouriteIds.collectAsState()
    val history      by viewModel.history.collectAsState()
    val historyMap   by viewModel.historyMap.collectAsState()
    val searchQuery  by viewModel.searchQuery.collectAsState()
    val isSearchLoading by viewModel.isSearchLoading.collectAsState()
    val isScanning   by viewModel.isScanning.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val autoCollapseGenres by viewModel.autoCollapseGenres.collectAsState()
    val searchHistory by viewModel.searchHistory.collectAsState()
    val searchHistoryEnabled by viewModel.searchHistoryEnabled.collectAsState()

    val currentSort = sorts[subTab] ?: AudioSort()
    val tabLabel = AudioTab.LABELS.getOrElse(subTab) { "" }

    // ── État local UI ─────────────────────────────────────────────────────────
    var queryActive by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showSort    by remember { mutableStateOf(false) }

    // Indicateur de chargement : seulement si le calcul dure (voir SPINNER_DELAY_MS).
    val showSpinner by produceState(false, isSearchLoading) {
        if (isSearchLoading) { delay(SPINNER_DELAY_MS); value = true } else value = false
    }

    // Le ViewModel pilote le classement par pertinence : actif seulement pendant la saisie.
    LaunchedEffect(queryActive) { viewModel.setSearchActive(queryActive) }

    // ── Historique de recherche ──────────────────────────────────────────────
    // Affiché dans la zone de résultats de la barre tant qu'elle est ACTIVE et VIDE, quelle que soit la sous-page ;
    // il disparaît dès qu'on tape une lettre (la sous-page filtrée prend sa place). Réglage désactivé → comportement d'avant.
    val historyShown = queryActive && searchQuery.isEmpty() && searchHistoryEnabled
    LaunchedEffect(historyShown) {
        viewModel.setSearchHistoryShown(historyShown)
        if (historyShown) {
            log("Historique de recherche", "affiché (sous-page $tabLabel) : ${searchHistory.size} élément(s) — " +
                    "${searchHistory.count { it is TrackHistoryItem }} chanson(s), ${searchHistory.count { it is ArtistHistoryItem }} artiste(s), " +
                    "${searchHistory.count { it is AlbumHistoryItem }} album(s), ${searchHistory.count { it is GenreHistoryItem }} genre(s)")
        } else if (queryActive && !searchHistoryEnabled && searchQuery.isEmpty()) {
            log("Historique de recherche", "non affiché : réglage désactivé (Préférences › Apparence › Page Audio)")
        }
    }
    DisposableEffect(Unit) { onDispose { viewModel.setSearchHistoryShown(false) } }

    // ── Recherche au-dessus d'un fond d'écran personnalisé ───────────────────
    // La zone de résultats du SearchBar (actif = page plein écran) était peinte en surfaceVariant OPAQUE : le fond d'écran
    // disparaissait derrière le défilement des chansons. Avec un fond perso, ce conteneur devient transparent (en
    // fondu) et les chansons défilent directement sur l'image, comme dans les onglets. Comme il ne cache plus rien,
    // la ligne d'onglets et la liste situées DESSOUS sont masquées pendant la recherche (sinon elles transparaîtraient).
    // Sans fond perso : cible constante (surfaceVariant, opacité 1) → aucune animation, comportement inchangé.
    val hasWallpaper = LocalHasCustomWallpaper.current
    val searchOverWallpaper = hasWallpaper && queryActive
    val searchContainerColor by animateColorAsState(
        targetValue = MaterialTheme.colorScheme.surfaceVariant.let { if (searchOverWallpaper) it.copy(alpha = 0f) else it },
        animationSpec = tween(SEARCH_FADE_MS),
        label = "SearchContainer",
    )
    val belowSearchAlpha by animateFloatAsState(
        targetValue = if (searchOverWallpaper) 0f else 1f,
        animationSpec = tween(SEARCH_FADE_MS),
        label = "BelowSearchAlpha",
    )
    var searchWallpaperLogged by remember { mutableStateOf(false) }   // évite un log « fermée » à chaque entrée sur la page
    LaunchedEffect(queryActive, hasWallpaper) {
        if (hasWallpaper && (queryActive || searchWallpaperLogged)) {
            log("Audio", "recherche ${if (queryActive) "ouverte" else "fermée"} avec fond d'écran personnalisé : " +
                    if (queryActive) "résultats sur fond transparent (le fond d'écran reste visible), onglets et liste masqués dessous"
                    else "fond du champ de recherche rétabli, onglets et liste ré-affichés")
        }
        searchWallpaperLogged = queryActive
    }

    // NOUVEAU — sélection multiple (partagée Pistes / Genres / résultats de recherche)
    val selectionResources = androidx.compose.ui.platform.LocalContext.current.resources
    val selection = rememberSelectionState("Audio")
    var groupRequest by remember { mutableStateOf<GroupRequest?>(null) }

    // Changement de sous-page (bouton, ou retour dans la pile) : le ViewModel vide la recherche,
    // on referme la saisie et les lignes cochées (invisibles ailleurs) sont décochées.
    LaunchedEffect(subTab) {
        viewModel.setActiveTab(subTab)
        queryActive = false
        selection.clear("changement de sous-onglet ($tabLabel)")
    }

    // ── Positions de défilement (restaurées au retour d'un détail / d'un autre onglet) ──
    val memory = viewModel.uiMemory
    // Une seule fois par entrée de pile, AVANT la création des états de liste ci-dessous :
    //  - RETOUR (instantané connu)  → défilement + genres exactement comme quand on a quitté l'entrée ;
    //  - ARRIVÉE par un bouton      → page propre : genres repliés si le réglage est activé.
    //
    // ORDRE IMPORTANT : l'instantané de l'entrée QUITTÉE (changement de sous-onglet) est rangé ici, PENDANT la composition et
    // AVANT toute restauration / tout repli — sinon on photographierait déjà l'état de la nouvelle entrée.
    val statesHolder = remember { ListStatesHolder() }
    val lastEntry = remember { longArrayOf(NO_ENTRY) }
    val restoredFromBack = remember(entryId) {
        val previous = lastEntry[0]
        if (previous != NO_ENTRY && previous != entryId) {
            statesHolder.saveScrollInto(memory)
            memory.saveSnapshot(previous)
            log("Audio", "changement d'entrée #$previous → #$entryId — instantané de #$previous rangé : ${memory.describeSnapshot(previous)}")
        }
        lastEntry[0] = entryId
        val restored = memory.restoreSnapshot(entryId)
        if (restored) {
            log("Audio", "entrée #$entryId ($tabLabel) retrouvée par retour — état restauré : ${memory.describeSnapshot(entryId)}")
        } else if (autoCollapseGenres) {
            memory.collapseAllGenres()
            memory.collapseAllArtists()
            log("Audio", "entrée #$entryId ($tabLabel) ouverte par un bouton — page propre : tous les genres (et artistes) repliés")
        } else {
            log("Audio", "entrée #$entryId ($tabLabel) ouverte par un bouton — repli automatique des genres désactivé : genres inchangés")
        }
        restored
    }
    val tracksState  = rememberLazyListState(memory.scrollIndex("tracks"), memory.scrollOffset("tracks"))
    val artistsState = rememberLazyListState(memory.scrollIndex("artists"), memory.scrollOffset("artists"))
    val albumsState  = rememberLazyGridState(memory.scrollIndex("albums"), memory.scrollOffset("albums"))
    val genresState  = rememberLazyListState(memory.scrollIndex("genres"), memory.scrollOffset("genres"))
    statesHolder.tracks = tracksState; statesHolder.artists = artistsState; statesHolder.albums = albumsState; statesHolder.genres = genresState

    // Instantané rangé en QUITTANT la page Audio (ouverture d'un artiste / album / de la lecture, autre onglet…).
    // (Un simple changement de sous-onglet est géré plus haut, pendant la composition.)
    val currentEntryId by rememberUpdatedState(entryId)
    DisposableEffect(Unit) {
        onDispose {
            val entryId = currentEntryId
            memory.saveScroll("tracks", tracksState.firstVisibleItemIndex, tracksState.firstVisibleItemScrollOffset)
            memory.saveScroll("artists", artistsState.firstVisibleItemIndex, artistsState.firstVisibleItemScrollOffset)
            memory.saveScroll("albums", albumsState.firstVisibleItemIndex, albumsState.firstVisibleItemScrollOffset)
            memory.saveScroll("genres", genresState.firstVisibleItemIndex, genresState.firstVisibleItemScrollOffset)
            memory.saveSnapshot(entryId)
            log("Audio", "sortie de l'entrée #$entryId ($tabLabel) — instantané rangé : ${memory.describeSnapshot(entryId)}")
        }
    }

    // Retour par le bouton : si la liste n'est pas encore remplie quand la page revient (recalcul en cours), la position demandée
    // serait ramenée à 0 par la liste vide. On la réapplique dès que la liste a assez d'éléments (3 s au plus).
    LaunchedEffect(entryId) {
        if (!restoredFromBack) return@LaunchedEffect
        val key = listOf("tracks", "artists", "albums", "genres").getOrElse(subTab) { "tracks" }
        val index = memory.scrollIndex(key)
        val offset = memory.scrollOffset(key)
        if (index == 0 && offset == 0) return@LaunchedEffect
        if (subTab == AudioTab.ALBUMS) {
            withTimeoutOrNull(3_000) { snapshotFlow { albumsState.layoutInfo.totalItemsCount }.first { it > index } }
            albumsState.scrollToItem(index, offset)
        } else {
            val state = when (subTab) { AudioTab.ARTISTS -> artistsState; AudioTab.GENRES -> genresState; else -> tracksState }
            withTimeoutOrNull(3_000) { snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > index } }
            state.scrollToItem(index, offset)
        }
        log("Audio", "position réappliquée après retour : $tabLabel → élément $index (+$offset px)")
    }

    // NOUVEAU — « tout sélectionner » : seulement dans l'onglet Titres, sur la liste AFFICHÉE (bibliothèque
    // entière, ou résultats de la recherche), et tant que tout n'est pas déjà coché.
    // Quand l'HISTORIQUE est affiché, « tout sélectionner » ne concerne que les chansons de l'historique (pas la bibliothèque).
    val historyTrackSongs = remember(searchHistory) { searchHistory.filterIsInstance<TrackHistoryItem>().map { it.song } }
    val selectAllAction: (() -> Unit)? = when {
        historyShown ->
            if (historyTrackSongs.isNotEmpty() && selection.count < historyTrackSongs.size) {
                { selection.selectAll(historyTrackSongs) }
            } else null
        subTab == AudioTab.TRACKS && tracks.songs.isNotEmpty() && selection.count < tracks.songs.size -> {
            { selection.selectAll(tracks.songs) }
        }
        else -> null
    }

    val openSelectionActions = {
        log("Audio", "menu d'actions sur la sélection (${selection.count}) — sous-onglet $tabLabel")
        groupRequest = GroupRequest(
            title = selectionLabel(selectionResources, selection.count),
            songs = selection.songs,
            onActionDone = { selection.clear("action effectuée") },
        )
    }

    // ── Historique de recherche : signalement des succès ─────────────────────────────────────────────
    // Une recherche est réussie quand elle MÈNE quelque part : chanson lancée, artiste / album ouvert, genre lu,
    // ajout à la file (voir SearchHistory.kt). Le ViewModel décide s'il faut enregistrer (barre non vide ou historique affiché).
    val recorder = remember(viewModel) { SearchSuccessRecorder { target, origin -> viewModel.recordSearchSuccess(target, origin) } }
    // Mêmes actions que celles reçues, mais « ajouter à la file » signale aussi le succès (⋮ d'une chanson, menus de groupe).
    val trackedActions = remember(actions, recorder) {
        SongActions(
            onAddToQueue    = { list -> recorder.queued(list, "ajout à la file de lecture"); actions.onAddToQueue(list) },
            onAddToPlaylist = actions.onAddToPlaylist,
            onSetFavourite  = actions.onSetFavourite,
            onShare         = actions.onShare,
        )
    }
    // Glissé vers la droite sur une chanson : même chose (le composant de ligne lit LocalSongQueueAdder).
    val parentQueueAdder = LocalSongQueueAdder.current
    val trackedQueueAdder: ((Song) -> Unit)? = remember(parentQueueAdder, recorder) {
        parentQueueAdder?.let { adder ->
            val wrapped: (Song) -> Unit = { song ->
                recorder.queued(listOf(song), "glissé vers la droite")
                adder(song)
            }
            wrapped
        }
    }
    val openArtist: (String) -> Unit = { name ->
        viewModel.recordSearchSuccess(SearchTarget.Artist(name), "ouverture de l'artiste")
        onNavigateToArtist(name)
    }
    val openAlbum: (String, String, String?) -> Unit = { name, artist, uri ->
        viewModel.recordSearchSuccess(SearchTarget.Album(name, artist), "ouverture de l'album")
        onNavigateToAlbum(name, artist, uri)
    }

    // Contenu d'une sous-page — utilisé À L'IDENTIQUE sous les onglets et dans la zone de résultats de la SearchBar.
    val content: @Composable (tab: Int, ownStates: Boolean, modifier: Modifier) -> Unit = { tab, ownStates, mod ->
        AudioTabContent(
            tab = tab,
            tracks = tracks, artists = artists, albums = albums, genres = genres,
            query = searchQuery,
            sortKey = "${currentSort.key}-${currentSort.descending}",
            currentSong = currentSong,
            favouriteIds = favouriteIds,
            selection = selection,
            actions = trackedActions,
            memory = memory,
            autoCollapseGenres = autoCollapseGenres,
            tracksState = if (ownStates) null else tracksState,
            artistsState = if (ownStates) null else artistsState,
            albumsState = if (ownStates) null else albumsState,
            genresState = if (ownStates) null else genresState,
            onPlayTrack = { song, list ->
                viewModel.recordSearchSuccess(SearchTarget.Track(song.id), "lecture d'une chanson")
                viewModel.playSong(song, list); onNavigateToPlayer()
            },
            onPlayAll = { list -> viewModel.playAll(list); onNavigateToPlayer() },   // lecture aléatoire de la liste : pas une cible précise
            onPlaySong = {
                viewModel.recordSearchSuccess(SearchTarget.Track(it.id), "lecture d'une chanson")
                viewModel.playSong(it); onNavigateToPlayer()
            },
            onPlayAlbum = { first ->
                viewModel.recordSearchSuccess(SearchTarget.Album(first.album, first.artist), "bouton ▶ de l'album")
                viewModel.playSong(first); onNavigateToPlayer()
            },
            onPlayGenre = { genreSongs ->
                val genreName = genreSongs.firstOrNull()?.genre.orEmpty().ifBlank { AudioLibraryIndex.NO_GENRE_LABEL }
                if (genreSongs.isNotEmpty()) viewModel.recordSearchSuccess(SearchTarget.GenrePlay(genreName), "bouton ▶ du genre")
                viewModel.playGenre(genreSongs); onNavigateToPlayer()
            },
            onNavigateToArtist = openArtist,
            onNavigateToAlbum = openAlbum,
            onShowInfo = onShowInfo,
            modifier = mod,
        )
    }

    // Tout l'écran partage l'enregistreur de succès et le glissé « suivi » (voir plus haut).
    CompositionLocalProvider(
        LocalSongQueueAdder provides trackedQueueAdder,
        LocalSearchSuccess provides recorder,
    ) {
        Column(modifier = modifier.fillMaxSize()) {

            // ── Barre de sélection (remplace la SearchBar) OU barre de recherche ──
            if (selection.isActive && !queryActive) {
                SelectionTopBar(state = selection, onOpenActions = openSelectionActions, onSelectAll = selectAllAction)
            } else {
                SearchBar(
                    query          = searchQuery,
                    onQueryChange  = viewModel::setSearchQuery,
                    onSearch       = { queryActive = false },
                    active         = queryActive,
                    onActiveChange = { queryActive = it },
                    placeholder    = { Text(stringResource(SEARCH_PLACEHOLDERS.getOrElse(subTab) { R.string.audio_search_default })) },
                    leadingIcon    = {
                        Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.audio_search_cd))
                    },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Petit indicateur de chargement tant que la recherche n'a pas produit ses
                            // résultats (affiché seulement si le calcul dure). Il remplace l'icône Historique.
                            if (showSpinner) {
                                CircularProgressIndicator(
                                    modifier = Modifier
                                        .padding(horizontal = 12.dp)
                                        .size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                            // MÊME POSITION, à gauche de l'historique : croix (barre remplie) OU bouton Trier (barre vide).
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = {
                                    log("Audio", "recherche : croix → vidage de la barre (texte précédent : « $searchQuery », sous-page $tabLabel)")
                                    viewModel.setSearchQuery("")
                                }) {
                                    Icon(
                                        imageVector        = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.audio_search_clear_cd),
                                        tint               = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                IconButton(onClick = {
                                    log("Audio", "bouton Trier touché — sous-page $tabLabel, tri actuel : ${currentSort.key} ${if (currentSort.descending) "décroissant" else "croissant"}")
                                    showSort = true
                                }) {
                                    Icon(
                                        imageVector        = FostivaSortIcon,   // trois traits centrés, de plus en plus courts (cône inversé)
                                        contentDescription = stringResource(R.string.audio_sort_button_cd),
                                        // Accent de marque quand le tri n'est pas celui par défaut (A → Z).
                                        tint               = if (currentSort.isDefault) MaterialTheme.colorScheme.onSurfaceVariant
                                        else MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            if (!showSpinner) {
                                IconButton(onClick = { showHistory = true }) {
                                    Icon(
                                        imageVector        = Icons.Rounded.History,
                                        contentDescription = stringResource(R.string.audio_history_button_cd),
                                        tint               = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    },
                    colors   = SearchBarDefaults.colors(
                        containerColor = searchContainerColor,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .tutorialTarget(TutorialTarget.AUDIO_SEARCH),
                ) {
                    // Résultats inline pendant la recherche active : la sous-page ACTUELLE, à l'identique.
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (selection.isActive) {
                            SelectionTopBar(state = selection, onOpenActions = openSelectionActions, onSelectAll = selectAllAction)
                        }
                        if (historyShown) {
                            SearchHistoryList(
                                items = searchHistory,
                                currentSong = currentSong,
                                favouriteIds = favouriteIds,
                                actions = trackedActions,
                                onPlayTrack = { song ->
                                    viewModel.recordSearchSuccess(SearchTarget.Track(song.id), "historique › lecture d'une chanson")
                                    viewModel.playSong(song); onNavigateToPlayer()
                                },
                                onOpenArtist = openArtist,
                                onOpenAlbum = openAlbum,
                                onPlayGenre = { item ->
                                    viewModel.recordSearchSuccess(item.target, "historique › lecture du genre")
                                    viewModel.playGenre(item.songs); onNavigateToPlayer()
                                },
                                onQueueItem = { item ->
                                    viewModel.recordSearchSuccess(item.target, "historique › glissé vers la droite")
                                    actions.onAddToQueue(item.songs)
                                },
                                onGoToArtist = { openArtist(it.artist) },
                                onGoToAlbum = { openAlbum(it.album, it.artist, it.artworkPath) },
                                onShowInfo = onShowInfo,
                                selection = selection,
                                onRemoveItem = { item -> viewModel.removeFromSearchHistory(listOf(item.target), "historique › croix d'une ligne") },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            content(subTab, true, Modifier.weight(1f))
                        }
                    }
                }
            }

            // ── Tout ce qui est SOUS la recherche : onglets + contenu (masqué pendant une recherche sur fond perso) ──
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer { alpha = belowSearchAlpha },   // lu dans le layer : aucune recomposition pendant le fondu
            ) {
                // ── Ligne de sous-onglets ─────────────────────────────────────────────
                ScrollableTabRow(
                    modifier         = Modifier.tutorialTarget(TutorialTarget.AUDIO_SUBTABS),
                    selectedTabIndex = subTab,
                    edgePadding      = 12.dp,
                    containerColor   = MaterialTheme.colorScheme.background,
                ) {
                    AudioTab.LABELS.forEachIndexed { index, label ->
                        Tab(
                            selected = subTab == index,
                            onClick  = { if (subTab != index) onSubTabChange(index) },
                            text     = {
                                Text(
                                    text  = stringResource(AudioTab.LABEL_RES[index]),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            },
                        )
                    }
                }

                // ── Zone de contenu animée ────────────────────────────────────────────
                // Fostiva — DJ IA v3 : message de découverte affiché quel que soit le
                // sous-onglet sélectionné tant que le scan initial tourne et qu'aucune
                // chanson n'est encore visible. Une fois des chansons présentes, les onglets
                // s'affichent normalement même si un scan incrémental tourne encore.
                if (isScanning && songs.isEmpty()) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(modifier = Modifier.padding(bottom = 12.dp))
                            Text(
                                text  = stringResource(R.string.audio_discovering_library),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    PullToRefreshBox(
                        isRefreshing = isRefreshing,
                        onRefresh    = {
                            log("Audio", "geste « tirer vers le bas » — sous-page $tabLabel → analyse de la bibliothèque + rechargement des pochettes")
                            viewModel.refreshLibrary(tabLabel)
                        },
                        modifier     = Modifier.weight(1f),
                    ) {
                        AnimatedContent(
                            targetState    = subTab,
                            transitionSpec = { fadeIn() togetherWith fadeOut() },
                            modifier       = Modifier.fillMaxSize(),
                            label          = "AudioSubTab",
                        ) { tab -> content(tab, false, Modifier) }
                    }
                }
            }
        }

        // ── Menu d'actions de groupe (sélection) ──────────────────────────────────
        GroupMenuHost(
            request      = groupRequest,
            actions      = actions,
            favouriteIds = favouriteIds,
            onClose      = { groupRequest = null },
            // Sélection faite DANS l'historique de recherche : ligne « Retirer de l'historique de recherche ».
            onRemoveFromSearchHistory = if (historyShown) {
                { songs: List<com.fostiva.app.data.model.Song> ->
                    viewModel.removeFromSearchHistory(songs.map { SearchTarget.Track(it.id) }, "historique › action de groupe sur la sélection")
                }
            } else null,
        )

        // ── Tri ───────────────────────────────────────────────────────────────────
        if (showSort) {
            AudioSortSheet(
                tab          = subTab,
                sort         = currentSort,
                onSortChange = { viewModel.setSort(subTab, it) },
                onDismiss    = { showSort = false },
            )
        }

        // ── Historique (bottom sheet) ─────────────────────────────────────────────
        if (showHistory) {
            // L'historique d'ÉCOUTE (⏱) n'a rien à voir avec l'historique de recherche : ses actions ne sont pas signalées.
            CompositionLocalProvider(LocalSongQueueAdder provides parentQueueAdder, LocalSearchSuccess provides null) {
                HistoryPanel(
                    history      = history,
                    songs        = historyMap,
                    sheetState   = historySheetState,
                    favouriteIds = favouriteIds,
                    actions      = actions,
                    onDismiss    = { showHistory = false },
                    onPlaySong   = { viewModel.playSong(it); onNavigateToPlayer() },
                    onGoToArtist = { onNavigateToArtist(it.artist) },
                    onGoToAlbum  = { onNavigateToAlbum(it.album, it.artist, it.artworkPath) },
                    onShowInfo   = onShowInfo,
                )
            }
        }
    }
}

/**
 * Contenu d'UNE sous-page. Les états de liste ([tracksState]…) valent null pour la zone de résultats
 * de la SearchBar (états propres, jetables) ; ceux d'[AudioScreen] sont, eux, mémorisés pour le retour.
 */
@Composable
private fun AudioTabContent(
    tab: Int,
    tracks: TrackListing,
    artists: Listing<ArtistEntry>,
    albums: Listing<AlbumEntry>,
    genres: Listing<GenreEntry>,
    query: String,
    sortKey: String,
    currentSong: Song?,
    favouriteIds: Set<Long>,
    selection: SelectionState,
    actions: SongActions,
    memory: AudioUiMemory,
    autoCollapseGenres: Boolean,
    tracksState: LazyListState?,
    artistsState: LazyListState?,
    albumsState: LazyGridState?,
    genresState: LazyListState?,
    onPlayTrack: (Song, List<Song>) -> Unit,
    onPlayAll: (List<Song>) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayAlbum: (Song) -> Unit,
    onPlayGenre: (List<Song>) -> Unit,
    onNavigateToArtist: (String) -> Unit,
    onNavigateToAlbum: (albumName: String, artistName: String, artworkUri: String?) -> Unit,
    onShowInfo: (Song) -> Unit,
    modifier: Modifier,
) {
    // Remonter en haut quand la requête OU le tri change (pas à chaque recomposition).
    val scrollKey = "$tab|$query|$sortKey"

    when (tab) {
        AudioTab.TRACKS -> TracksTab(
            listing      = tracks,
            currentSong  = currentSong,
            favouriteIds = favouriteIds,
            selection    = selection,
            actions      = actions,
            onPlaySong   = { onPlayTrack(it, tracks.songs) },
            // Bouton flottant : lit la liste AFFICHÉE (bibliothèque entière, ou résultats de la recherche).
            onPlayAll    = { onPlayAll(tracks.songs) },
            onGoToArtist = { onNavigateToArtist(it.artist) },
            onGoToAlbum  = { onNavigateToAlbum(it.album, it.artist, it.artworkPath) },
            onShowInfo   = onShowInfo,
            listState    = tracksState ?: rememberLazyListState(),
            scrollKey    = scrollKey,
            modifier     = modifier,
        )

        AudioTab.ARTISTS -> ArtistsTab(
            listing       = artists,
            favouriteIds  = favouriteIds,
            actions       = actions,
            selection     = selection,
            memory        = memory,
            onPlaySong    = onPlaySong,
            onGoToArtist  = { onNavigateToArtist(it.artist) },
            onGoToAlbum   = { onNavigateToAlbum(it.album, it.artist, it.artworkPath) },
            onShowInfo    = onShowInfo,
            onArtistClick = onNavigateToArtist,
            listState     = artistsState ?: rememberLazyListState(),
            scrollKey     = scrollKey,
            modifier      = modifier,
        )

        AudioTab.ALBUMS -> AlbumsTab(
            listing      = albums,
            favouriteIds = favouriteIds,
            actions      = actions,
            currentSong  = currentSong,
            onAlbumClick = onNavigateToAlbum,
            onPlayFirst  = onPlayAlbum,
            gridState    = albumsState ?: rememberLazyGridState(),
            scrollKey    = scrollKey,
            modifier     = modifier,
        )

        else -> GenresTab(
            listing      = genres,
            favouriteIds = favouriteIds,
            selection    = selection,
            actions      = actions,
            memory       = memory,
            onPlaySong   = onPlaySong,
            onPlayGenre  = onPlayGenre,
            onGoToArtist = { onNavigateToArtist(it.artist) },
            onGoToAlbum  = { onNavigateToAlbum(it.album, it.artist, it.artworkPath) },
            onShowInfo   = onShowInfo,
            listState    = genresState ?: rememberLazyListState(),
            scrollKey    = scrollKey,
            autoCollapse = autoCollapseGenres,
            modifier     = modifier,
        )
    }
}

/**
 * Remonte la liste en haut quand [key] change (nouvelle requête, nouveau tri), mais seulement une
 * fois les NOUVEAUX résultats ([listing]) arrivés — le calcul est asynchrone. Jamais à la première
 * composition (sinon la position restaurée au retour d'un détail serait écrasée) ni quand [listing]
 * change pour une autre raison (favori, scan…).
 */
@Composable
internal fun <L> ScrollToTopOnChange(key: Any?, listing: L, scrollToTop: suspend () -> Unit) {
    val latest by rememberUpdatedState(listing)
    val seen = remember { arrayOf<Any?>(key) }
    LaunchedEffect(key) {
        if (seen[0] == key) return@LaunchedEffect
        seen[0] = key
        val before = latest
        withTimeoutOrNull(500) { snapshotFlow { latest }.first { it !== before } }
        scrollToTop()
    }
}

/** Valeur « aucune entrée affichée pour l'instant » (identifiants d'entrées de pile toujours positifs). */
private const val NO_ENTRY = -1L

/** Références aux 4 états de défilement de la composition précédente (pour ranger l'instantané avant de changer d'entrée). */
private class ListStatesHolder {
    var tracks: LazyListState? = null
    var artists: LazyListState? = null
    var albums: LazyGridState? = null
    var genres: LazyListState? = null

    fun saveScrollInto(memory: AudioUiMemory) {
        tracks?.let  { memory.saveScroll("tracks",  it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) }
        artists?.let { memory.saveScroll("artists", it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) }
        albums?.let  { memory.saveScroll("albums",  it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) }
        genres?.let  { memory.saveScroll("genres",  it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) }
    }
}