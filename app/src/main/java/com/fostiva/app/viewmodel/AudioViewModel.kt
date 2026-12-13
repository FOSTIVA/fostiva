package com.fostiva.app.viewmodel

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.audio.MediaServiceConnection
import com.fostiva.app.audio.QueueManager
import com.fostiva.app.data.model.PlayHistory
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.FavoritesPlaylistManager
import com.fostiva.app.data.repository.PlayHistoryRepository
import com.fostiva.app.data.repository.PlaylistRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.scanner.LibraryScanner
import com.fostiva.app.ui.audio.SearchHistoryCodec
import com.fostiva.app.ui.audio.SearchHistoryItem
import com.fostiva.app.ui.audio.SearchHistoryResolver
import com.fostiva.app.ui.audio.SearchTarget
import com.fostiva.app.ui.audio.describe
import com.fostiva.app.ui.player.PlayerUiLog
import com.fostiva.app.util.AudioLibraryIndex
import com.fostiva.app.util.AudioSort
import com.fostiva.app.util.AudioSortKey
import com.fostiva.app.util.AudioTab
import com.fostiva.app.util.ArtistEntry
import com.fostiva.app.util.AlbumEntry
import com.fostiva.app.util.GenreEntry
import com.fostiva.app.util.Listing
import com.fostiva.app.util.TrackListing
import com.fostiva.app.data.model.ScanResult
import com.fostiva.app.util.ArtworkReloader
import com.fostiva.app.util.PermissionHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class AudioViewModel @Inject constructor(
    private val songRepository       : SongRepository,
    private val playHistoryRepository: PlayHistoryRepository,
    private val playlistRepository   : PlaylistRepository,
    private val mediaConnection      : MediaServiceConnection,
    private val queueManager         : QueueManager,
    private val libraryScanner       : LibraryScanner,
    // NOUVEAU — voir toggleFavourite() : nécessaire pour synchroniser la
    // playlist "❤ Favoris" en temps réel (même mécanisme que le cœur de
    // la page de lecture, voir PlayerViewModel.toggleFavorite).
    private val favoritesPlaylistManager: FavoritesPlaylistManager,
    // NOUVEAU — journal commun (DjLogger, catégorie UI) : actions file d'attente /
    // favoris / lecture de la page Audio, pour qu'un simple fichier de logs suffise
    // à reconstituer ce que l'utilisateur a fait.
    private val log: PlayerUiLog,
    // AJOUT — rafraîchissement par tirage (voir refreshLibrary) : autorisation audio, rechargement des pochettes (ArtworkReloader, partagé avec l'écran d'une playlist).
    @ApplicationContext private val context: Context,
    private val artworkReloader: ArtworkReloader,
    // AJOUT — réglages de la page Audio (Préférences › Apparence › Page Audio) : genres repliés automatiquement, tris mémorisés.
    private val userPreferences: UserPreferences,
) : ViewModel() {

    companion object {
        private const val SUBSCRIPTION_TIMEOUT = 5_000L
        private const val HISTORY_LIMIT        = 30
        private const val INDEX_REBUILD_DEBOUNCE_MS = 400L
        private const val TAG = "AudioVM"
        private const val REFRESH_SCAN_TIMEOUT_MS = 120_000L
    }

    /** Point d'entrée des logs UI (composables → fichier de logs commun) — voir [com.fostiva.app.ui.audio.LocalUiLog]. */
    fun logUi(tag: String, message: String) = log.i(tag, message)

    private fun titles(songs: List<Song>, max: Int = 8): String =
        songs.take(max).joinToString(" | ") { "'${it.displayTitle.take(30)}'(${it.id})" } +
                if (songs.size > max) " … (+${songs.size - max})" else ""

    // Fostiva — DJ IA v3 : même état de découverte que BrowseScreen (voir
    // discussion — "il faut que ce soit aussi le cas pour toutes les sous-pages
    // de Audio"), pour afficher le même message tant que le scan initial tourne.
    val isScanning: StateFlow<Boolean> = libraryScanner.scanResults
        .map { result ->
            result !is com.fostiva.app.data.model.ScanResult.Completed &&
                    result !is com.fostiva.app.data.model.ScanResult.Failed
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), libraryScanner.isScanning)

    // ── Rafraîchissement par tirage vers le bas (sous-pages Pistes / Artistes / Albums / Genres) ──
    //
    // Fait deux choses : (1) relance l'analyse de la bibliothèque, comme « Analyser maintenant » dans les Préférences
    // ([LibraryScanner.scan] forcé) ; (2) recharge toutes les pochettes : fichiers du cache disparus ré-extraits, caches
    // Coil (mémoire + disque) vidés, puis signal [ArtworkReload] qui force chaque vignette à refaire sa requête.
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    fun refreshLibrary(subTabLabel: String) {
        if (_isRefreshing.value) {
            log.i(TAG, "rafraîchissement ignoré : déjà en cours (sous-page $subTabLabel)")
            return
        }
        if (!PermissionHelper.hasAudioPermission(context)) {
            log.w(TAG, "rafraîchissement impossible : autorisation audio non accordée (sous-page $subTabLabel)")
            return
        }
        _isRefreshing.value = true
        viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            log.i(TAG, "rafraîchissement demandé (tirer vers le bas) — sous-page $subTabLabel : analyse de la bibliothèque puis rechargement des pochettes")
            try {
                // ── 1. Analyse : on attend la FIN du scan lancé (ou déjà en cours), pas le résultat mémorisé d'un ancien scan ──
                val finished = CompletableDeferred<ScanResult>()
                var seenStart = libraryScanner.isScanning
                val watcher = launch {
                    libraryScanner.scanResults.collect { r ->
                        when (r) {
                            is ScanResult.Started, is ScanResult.Progress -> seenStart = true
                            is ScanResult.Completed, is ScanResult.Failed -> if (seenStart) finished.complete(r)
                        }
                    }
                }
                if (libraryScanner.isScanning) log.i(TAG, "rafraîchissement : un scan est déjà en cours — on attend sa fin")
                else libraryScanner.scan(force = true)
                val result = withTimeoutOrNull(REFRESH_SCAN_TIMEOUT_MS) { finished.await() }
                watcher.cancel()
                log.i(TAG, "rafraîchissement : analyse " + when (result) {
                    is ScanResult.Completed -> "terminée (+${result.newSongs} nouvelle(s), ~${result.updatedSongs} mise(s) à jour, !${result.missingSongs} manquante(s), total=${result.totalSongs}) en ${System.currentTimeMillis() - t0} ms"
                    is ScanResult.Failed    -> "ÉCHOUÉE : ${result.reason}"
                    else                    -> "sans réponse après ${REFRESH_SCAN_TIMEOUT_MS / 1000} s — on poursuit avec le rechargement des pochettes"
                })

                // ── 2. Pochettes : réparation des chemins manquants, caches d'images vidés, signal de rechargement (code partagé) ──
                artworkReloader.reload(null, "page Audio › $subTabLabel")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log.e(TAG, "rafraîchissement : erreur — ${e.localizedMessage}", e)
            } finally {
                _isRefreshing.value = false
                log.i(TAG, "rafraîchissement terminé en ${System.currentTimeMillis() - t0} ms (sous-page $subTabLabel)")
            }
        }
    }

    // ── Sous-onglet actif ─────────────────────────────────────────────────────
    //
    // La sous-page affichée est possédée par la pile de navigation de ui/FostivaApp.kt (pour que
    // « retour » revienne à la sous-page précédente) ; AudioScreen la communique ici avec
    // [setActiveTab]. Le ViewModel n'en a besoin que pour ne calculer QUE la liste visible.

    private val _activeTab = MutableStateFlow(AudioTab.TRACKS)
    val activeTab: StateFlow<Int> = _activeTab.asStateFlow()

    /**
     * Change de sous-page. Une barre de recherche remplie est VIDÉE (la recherche d'une sous-page
     * n'a pas de sens dans une autre : on cherche des artistes, des albums, des genres ou des pistes).
     */
    fun setActiveTab(index: Int) {
        val previous = _activeTab.value
        if (previous == index) return
        _activeTab.value = index
        val cleared = _searchQuery.value
        log.i(
            TAG,
            "sous-page : ${AudioTab.LABELS.getOrElse(previous) { previous.toString() }} → " +
                    "${AudioTab.LABELS.getOrElse(index) { index.toString() }}" +
                    if (cleared.isNotEmpty()) " — barre de recherche vidée (texte précédent : « $cleared »)" else "",
        )
        _searchQuery.value = ""
        _searchActive.value = false
    }

    // ── Tri (un réglage PAR sous-page) ────────────────────────────────────────

    private val _sorts = MutableStateFlow<Map<Int, AudioSort>>(emptyMap())
    val sorts: StateFlow<Map<Int, AudioSort>> = _sorts.asStateFlow()

    /** Réglage « Replier automatiquement les genres » (un seul genre déplié à la fois) — activé par défaut. */
    val autoCollapseGenres: StateFlow<Boolean> = userPreferences.autoCollapseGenres
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)   // Eagerly : la valeur réelle est prête avant la 1re composition d'AudioScreen

    // MÉMORISATION DES TRIS (réglage « Mémoriser le tri », désactivé par défaut) : format texte compact « onglet,CLÉ,sens »
    // séparés par « ; » (ex. « 0,ALPHA,0;3,RECENT,1 »). Lu une fois au lancement ; réécrit à chaque changement de tri tant
    // que le réglage est activé ; les préférences effacent le texte quand on désactive le réglage.
    private fun encodeSorts(map: Map<Int, AudioSort>): String =
        map.entries.sortedBy { it.key }.joinToString(";") { (tab, s) -> "$tab,${s.key.name},${if (s.descending) 1 else 0}" }

    private fun decodeSorts(text: String): Map<Int, AudioSort> = buildMap {
        text.split(';').forEach { part ->
            val f = part.split(',')
            val tab = f.getOrNull(0)?.toIntOrNull() ?: return@forEach
            val key = runCatching { AudioSortKey.valueOf(f.getOrNull(1) ?: "") }.getOrNull()
                ?.takeIf { it != AudioSortKey.MANUAL } ?: return@forEach
            put(tab, AudioSort(key, f.getOrNull(2) == "1"))
        }
    }

    init {
        viewModelScope.launch {
            var isFirstValue = true
            userPreferences.rememberSorts.distinctUntilChanged().collect { enabled ->
                if (isFirstValue) {
                    isFirstValue = false
                    if (enabled) {
                        val stored = decodeSorts(userPreferences.sortsStored.first())
                        if (stored.isNotEmpty()) {
                            _sorts.value = stored + _sorts.value   // un tri déjà changé pendant le chargement l'emporte
                            log.i(TAG, "tris restaurés depuis les préférences : ${stored.entries.joinToString { (t, s) -> "${AudioTab.LABELS.getOrElse(t) { t.toString() }}=${describe(s)}" }}")
                        } else log.i(TAG, "mémorisation des tris activée — aucun tri enregistré pour l'instant")
                    } else log.i(TAG, "mémorisation des tris désactivée — les tris repartent de A → Z à chaque lancement")
                } else if (enabled) {
                    userPreferences.setSortsStored(encodeSorts(_sorts.value))
                    log.i(TAG, "mémorisation des tris activée — tris actuels enregistrés")
                } else log.i(TAG, "mémorisation des tris désactivée — tris enregistrés effacés")
            }
        }
    }

    fun setSort(tab: Int, sort: AudioSort) {
        val old = _sorts.value[tab] ?: AudioSort()
        if (old == sort) return
        _sorts.value = _sorts.value + (tab to sort)
        viewModelScope.launch {
            if (userPreferences.rememberSorts.first()) userPreferences.setSortsStored(encodeSorts(_sorts.value))
        }
        log.i(
            TAG,
            "tri ${AudioTab.LABELS.getOrElse(tab) { tab.toString() }} : " +
                    "${describe(old)} → ${describe(sort)}",
        )
    }

    private fun describe(s: AudioSort): String =
        "${s.key.name.lowercase()} ${if (s.descending) "décroissant" else "croissant"}"

    // ── Recherche ─────────────────────────────────────────────────────────────
    //
    // REFONTE (voir discussion — recherche par sous-page + spontanéité) :
    //  - la recherche cible la SOUS-PAGE affichée (voir [AudioLibraryIndex]) ;
    //  - plus de debounce de 300 ms : chaque frappe lance un calcul sur Dispatchers.Default,
    //    annulé dès que la frappe suivante arrive (transformLatest + vérification régulière
    //    d'annulation dans les boucles) — les résultats suivent le doigt sans geler l'UI ;
    //  - l'index (chaînes normalisées, regroupements artistes / albums / genres) n'est
    //    reconstruit que quand la bibliothèque change, hors thread principal, en réutilisant
    //    les morceaux inchangés (un simple favori ne refait pas toute la normalisation).

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /** true tant que la barre de recherche est « active » (ouverte, saisie en cours) — voir [setSearchActive]. */
    private val _searchActive = MutableStateFlow(false)

    /**
     * Pendant la saisie (barre active, texte non vide) les résultats sont classés par PERTINENCE.
     * Dès qu'on quitte la saisie — même avec une barre pleine — le filtre reste mais l'ordre
     * redevient celui du tri choisi pour la sous-page.
     */
    fun setSearchActive(active: Boolean) {
        if (_searchActive.value == active) return
        _searchActive.value = active
        log.i(TAG, "recherche : mode saisie ${if (active) "ON (classement par pertinence)" else "OFF (tri choisi)"} — texte « ${_searchQuery.value} »")
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    /** Dernière requête dont le résultat a été publié — sert à [isSearchLoading]. */
    private val computedQuery = MutableStateFlow("")

    /** true entre la frappe et la publication des résultats (l'UI n'affiche l'indicateur qu'après un court délai). */
    val isSearchLoading: StateFlow<Boolean> = combine(_searchQuery, computedQuery) { q, done ->
        q.isNotBlank() && q != done
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), false)

    // CORRECTIF (voir discussion — freeze/ANR à l'affichage de la bibliothèque) :
    // pendant un scan, la table des chansons peut recevoir des centaines d'insertions en
    // quelques secondes ; songRepository.observeAllSongs() ré-émet à CHAQUE insertion (Room).
    // Le debounce laisse le scan « se calmer » avant de reconstruire UNE seule fois l'index.
    private val index: StateFlow<AudioLibraryIndex> = songRepository.observeAllSongs()
        .debounce(INDEX_REBUILD_DEBOUNCE_MS)
        .scan(AudioLibraryIndex.EMPTY) { previous, list ->
            val t0 = System.currentTimeMillis()
            val built = AudioLibraryIndex.build(list, previous.takeIf { it !== AudioLibraryIndex.EMPTY })
            log.i(TAG, "index de la bibliothèque : ${list.size} titre(s) indexé(s) en ${System.currentTimeMillis() - t0} ms")
            built
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), AudioLibraryIndex.EMPTY)

    private data class Inputs(
        val index: AudioLibraryIndex,
        val query: String,
        val byRelevance: Boolean,
        val sorts: Map<Int, AudioSort>,
        val tab: Int,
    ) {
        fun sortFor(t: Int): AudioSort = sorts[t] ?: AudioSort()
    }

    private val inputs: Flow<Inputs> = combine(index, _searchQuery, _searchActive, _sorts, _activeTab) { idx, q, active, sorts, tab ->
        Inputs(idx, q, byRelevance = active && q.isNotBlank(), sorts = sorts, tab = tab)
    }

    /**
     * Calcule la liste d'UNE sous-page, seulement quand elle est la sous-page active (les autres
     * conservent leur dernier résultat). Tourne sur Dispatchers.Default, annulable.
     */
    private fun <T : Any> listingFor(tab: Int, initial: T, compute: (Inputs, check: () -> Unit) -> T): StateFlow<T> =
        inputs
            .transformLatest { input ->
                if (input.tab != tab) return@transformLatest
                val job = currentCoroutineContext()[Job]
                val t0 = System.nanoTime()
                val result = compute(input) { job?.ensureActive() }
                val ms = (System.nanoTime() - t0) / 1_000_000
                if (input.query.isNotBlank() || ms >= 30) {
                    log.i(
                        TAG,
                        "${AudioTab.LABELS[tab]} : " +
                                (if (input.query.isNotBlank()) "recherche « ${input.query} » " +
                                        "(${if (input.byRelevance) "classée par pertinence" else "tri ${describe(input.sortFor(tab))}"})"
                                else "affichage tri ${describe(input.sortFor(tab))}") +
                                " → ${sizeOf(result)} résultat(s) en $ms ms",
                    )
                }
                emit(result)
                computedQuery.value = input.query
            }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), initial)

    private fun sizeOf(r: Any): Int = when (r) {
        is TrackListing -> r.songs.size
        is Listing<*> -> r.items.size
        else -> 0
    }

    val trackListing: StateFlow<TrackListing> = listingFor(AudioTab.TRACKS, TrackListing(emptyList(), null)) { i, check ->
        i.index.tracks(i.query, i.sortFor(AudioTab.TRACKS), i.byRelevance, check)
    }

    val artistListing: StateFlow<Listing<ArtistEntry>> = listingFor(AudioTab.ARTISTS, Listing(emptyList(), true)) { i, check ->
        i.index.artists(i.query, i.sortFor(AudioTab.ARTISTS), i.byRelevance, check)
    }

    val albumListing: StateFlow<Listing<AlbumEntry>> = listingFor(AudioTab.ALBUMS, Listing(emptyList(), true)) { i, check ->
        i.index.albums(i.query, i.sortFor(AudioTab.ALBUMS), i.byRelevance, check)
    }

    val genreListing: StateFlow<Listing<GenreEntry>> = listingFor(AudioTab.GENRES, Listing(emptyList(), true)) { i, check ->
        i.index.genres(i.query, i.sortFor(AudioTab.GENRES), i.byRelevance, check)
    }

    // ── Piste en cours (dérivée du service) ───────────────────────────────────

    val currentSong: StateFlow<Song?> = mediaConnection.playbackState
        .map { it.currentSong }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), null)

    // ── Favoris ───────────────────────────────────────────────────────────────

    val favouriteIds: StateFlow<Set<Long>> = songRepository.observeFavorites()
        .flatMapLatest { favs -> flowOf(favs.map { it.id }.toSet()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), emptySet())

    // ── Bibliothèque complète ─────────────────────────────────────────────────

    /**
     * TOUTE la bibliothèque, JAMAIS filtrée par la recherche. (Avant, `songs` était la liste
     * filtrée : les écrans Artiste / Album, la lecture depuis Parcourir et « lire tout » ne
     * voyaient donc que les résultats de la recherche en cours.)
     */
    val songs: StateFlow<List<Song>> = index
        .map { it.songs }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), emptyList())

    // ── Historique de recherche (voir ui/audio/SearchHistory.kt) ──────────────
    //
    // On mémorise les 30 dernières recherches RÉUSSIES : ce à quoi elles ont mené (chanson lancée, artiste / album
    // ouvert, genre lu, ajout à la file), pas le texte tapé. La liste est affichée par AudioScreen quand la barre de
    // recherche est active et vide. Stockage : texte compact dans les préférences (survit au redémarrage).

    /** Réglage « Historique de recherche » (Préférences › Apparence › Page Audio) — activé par défaut. */
    val searchHistoryEnabled: StateFlow<Boolean> = userPreferences.searchHistoryEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)   // Eagerly : prêt avant la 1re composition d'AudioScreen

    private val storedSearchTargets: StateFlow<List<SearchTarget>> = userPreferences.searchHistoryStored
        .map { SearchHistoryCodec.decode(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Historique prêt à afficher : cibles mémorisées retrouvées dans la bibliothèque ACTUELLE (les supprimées sont omises). */
    val searchHistory: StateFlow<List<SearchHistoryItem>> = combine(storedSearchTargets, index) { targets, idx ->
        SearchHistoryResolver.resolve(targets, idx.songs)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), emptyList())

    /** true tant que la liste d'historique est affichée (barre active ET vide) — signalé par AudioScreen. */
    private val _historyShown = MutableStateFlow(false)

    fun setSearchHistoryShown(shown: Boolean) {
        if (_historyShown.value == shown) return
        _historyShown.value = shown
        log.i(TAG, "historique de recherche : liste ${if (shown) "affichée" else "masquée"} " +
                "(sous-page ${AudioTab.LABELS.getOrElse(_activeTab.value) { "?" }}, ${storedSearchTargets.value.size} élément(s) mémorisé(s))")
    }

    /**
     * Signale qu'une action vient de MENER QUELQUE PART : chanson lancée, artiste / album ouvert, genre lu, ajout à la file.
     * Enregistré seulement si la barre de recherche contient du texte (une simple navigation n'est pas une recherche),
     * OU si la liste d'historique est affichée (réutiliser un élément de l'historique le fait remonter en tête) ; et si le
     * réglage est activé. L'élément est placé en tête, sans doublon, 30 au maximum.
     *
     * @param origin libellé français de l'action, pour le journal.
     */
    fun recordSearchSuccess(target: SearchTarget, origin: String) {
        val query = _searchQuery.value
        val fromHistory = _historyShown.value
        if (query.isBlank() && !fromHistory) return
        val tab = AudioTab.LABELS.getOrElse(_activeTab.value) { "?" }
        viewModelScope.launch {
            if (!userPreferences.searchHistoryEnabled.first()) {
                log.i(TAG, "historique de recherche : succès ignoré (réglage désactivé) — ${target.describe()} · origine : $origin")
                return@launch
            }
            userPreferences.updateSearchHistory { stored ->
                SearchHistoryCodec.encode(SearchHistoryCodec.withFront(SearchHistoryCodec.decode(stored), target))
            }
            val title = (target as? SearchTarget.Track)
                ?.let { t -> index.value.songs.firstOrNull { it.id == t.id }?.displayTitle?.take(40) }
            log.i(
                TAG,
                "historique de recherche : succès enregistré — ${target.describe()}${title?.let { " « $it »" } ?: ""} · origine : $origin · " +
                        if (fromHistory && query.isBlank()) "depuis l'historique (l'élément remonte en tête)"
                        else "recherche « $query » (sous-page $tab)",
            )
        }
    }

    /**
     * Retire de l'historique les éléments [targets] : croix d'une ligne, ou action « Retirer de l'historique » sur une sélection
     * de chansons. Les autres éléments gardent leur ordre. [origin] : libellé français de l'action, pour le journal.
     */
    fun removeFromSearchHistory(targets: List<SearchTarget>, origin: String) {
        if (targets.isEmpty()) return
        val keys = targets.map { it.storageKey }.toSet()
        viewModelScope.launch {
            val before = storedSearchTargets.value.size
            userPreferences.updateSearchHistory { stored ->
                SearchHistoryCodec.encode(SearchHistoryCodec.decode(stored).filterNot { it.storageKey in keys })
            }
            log.i(
                TAG,
                "historique de recherche : ${targets.size} élément(s) retiré(s) (avant : $before mémorisé(s)) — " +
                        targets.take(10).joinToString(" ; ") { it.describe() } +
                        (if (targets.size > 10) " ; … (+${targets.size - 10})" else "") + " · origine : $origin",
            )
        }
    }

    // ── Mémoire de l'UI (retour depuis un détail / un autre onglet) ───────────

    /** Positions de défilement et genres dépliés des sous-pages : survit à la sortie de [AudioScreen]. */
    val uiMemory = AudioUiMemory()

    // ── Albums (résumés SQL — conservé pour d'éventuels usages externes) ──────

    val albumSummaries = songRepository.observeAlbumSummaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), emptyList())

    // ── Historique ────────────────────────────────────────────────────────────

    /**
     * Les [HISTORY_LIMIT] pistes les plus récemment jouées (dédupliquées).
     * Émis par [PlayHistoryRepository.observeRecentSongs].
     *
     * On reconstruit :
     *  - [history] : List<PlayHistory> synthétique avec un playedAt approximatif
     *    (System.currentTimeMillis() au moment de l'émission, suffisant pour
     *    l'affichage relatif). Le timestamp réel par piste n'est pas exposé par
     *    le DAO en Flow ; pour l'avoir précisément il faudrait ajouter une query
     *    dédiée. Pour l'instant on utilise un index décroissant simulant l'ordre.
     *  - [historyMap] : Map<Long, Song> pour lookup O(1) dans HistoryPanel.
     *
     * Note : le DAO déduplique par song_id (dernière écoute), donc une même piste
     * n'apparaît qu'une fois dans la liste, triée du plus récent au plus ancien.
     */
    private val _recentSongs: StateFlow<List<Song>> =
        playHistoryRepository.observeRecentSongs(HISTORY_LIMIT)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), emptyList())

    /**
     * Liste synthétique de [PlayHistory] pour [HistoryPanel].
     * Chaque entrée reçoit un id unique (index) et un playedAt décroissant
     * simulé (now - index * 1min) pour que [formatRelativeTime] affiche
     * "à l'instant", "il y a 1 min", etc. de façon cohérente avec l'ordre.
     *
     * Pour des timestamps précis, ajouter `observeRecentHistory()` dans le DAO
     * (cf. TODO dans PlayHistoryDao) et brancher ici.
     */
    val history: StateFlow<List<PlayHistory>> = _recentSongs
        .map { songs ->
            val now = System.currentTimeMillis()
            songs.mapIndexed { index, song ->
                PlayHistory(
                    id       = index.toLong(),
                    songId   = song.id,
                    playedAt = now - index * 60_000L, // décroissant d'1 min par rang
                    source   = PlayHistory.Source.MANUAL,
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), emptyList())

    /**
     * Map songId → Song pour lookup O(1) dans [HistoryPanel].
     */
    val historyMap: StateFlow<Map<Long, Song>> = _recentSongs
        .map { songs -> songs.associateBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT), emptyMap())

    // ── Lecture ───────────────────────────────────────────────────────────────

    /**
     * Lance la lecture d'une chanson.
     *
     * FIX — Chanson qui recommence au lieu de jouer la nouvelle sélectionnée :
     *
     * PROBLÈME : L'ancienne version appelait toujours mediaConnection.playSongs()
     * qui rechargeait TOUTE la liste → QueueManager.load() → Fisher-Yates shuffle
     * si shuffle ON → nouvelle queue → player.stop() + clearMediaItems() +
     * setMediaItem(song) → redémarre depuis zéro.
     * Si l'utilisateur tapait sur une autre chanson pendant la lecture,
     * la queue était rechargée depuis le début avec le mauvais startIndex
     * (causé par le re-shuffle qui changeait l'ordre).
     *
     * FIX :
     *   1. Si [song] est déjà dans la queue courante du service → skipToQueueIndex.
     *      La lecture saute directement à la bonne piste sans interrompre le player.
     *   2. Si la liste passée est différente de la queue courante, OU si la chanson
     *      n'est pas dans la queue → recharger la liste (comportement normal).
     *
     * Résultat : taper sur une chanson dans la même liste ne reshufle plus,
     * ne redémarre plus la piste courante, et joue immédiatement la bonne chanson.
     */
    /** [curated] : la liste est une playlist choisie par l'utilisateur (ses enchaînements sont mixés en lecture linéaire). */
    fun playSong(song: Song, songList: List<Song> = songs.value, curated: Boolean = false) {
        val currentQueue = queueManager.queue
        log.i(TAG, "playSong '${song.displayTitle.take(40)}'(${song.id}) — liste de ${songList.size} titre(s), file actuelle=${currentQueue.size}")

        // Cas 1 : la chanson est déjà dans la queue active → simple saut d'index
        val indexInQueue = currentQueue.indexOfFirst { it.id == song.id }
        if (indexInQueue >= 0 && currentQueue.map { it.id } == songList.map { it.id }) {
            mediaConnection.skipToQueueIndex(indexInQueue)
            return
        }

        // Cas 2 : nouvelle liste ou chanson absente → recharger la queue
        val startIndex = songList.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        mediaConnection.playSongs(
            songs       = songList,
            startIndex  = startIndex,
            shuffleMode = null,  // conserve le mode shuffle courant
            curated     = curated,
        )

        viewModelScope.launch {
            playHistoryRepository.recordPlay(song.id)
        }
    }

    /**
     * FIX PLAYALL : joue la liste affichée (par défaut toute la bibliothèque) depuis une chanson aléatoire.
     * Les suivantes sont déterminées par le mode de lecture actuel
     * (linéaire, shuffle, smart shuffle) choisi dans la page lecture.
     */
    fun playAll(list: List<Song> = songs.value) {
        val allSongs = list
        if (allSongs.isEmpty()) return
        val randomStart = allSongs.indices.random()
        log.i(TAG, "playAll — ${allSongs.size} titre(s), départ aléatoire à l'index $randomStart")
        mediaConnection.playSongs(
            songs       = allSongs,
            startIndex  = randomStart,
            shuffleMode = null,
        )
    }

    /**
     * FIX PLAYGENRE : joue toutes les chansons d'un genre depuis une chanson aléatoire.
     */
    fun playGenre(genreSongs: List<Song>) {
        if (genreSongs.isEmpty()) return
        val randomStart = genreSongs.indices.random()
        log.i(TAG, "playGenre — ${genreSongs.size} titre(s), départ aléatoire à l'index $randomStart")
        mediaConnection.playSongs(
            songs       = genreSongs,
            startIndex  = randomStart,
            shuffleMode = null,
        )
    }

    /**
     * CORRIGÉ — bascule le statut favori.
     * Appelait auparavant songRepository.setFavorite directement, en
     * court-circuitant FavoritesPlaylistManager : le flag changeait bien
     * en DB (favouriteIds/l'icône se mettaient à jour), mais la playlist
     * "❤ Favoris" elle-même n'était JAMAIS synchronisée par cette voie —
     * seul un redémarrage de l'app (MainActivity.rebuildFavoritesPlaylist())
     * la recalculait. FIX : route par favoritesPlaylistManager.syncFavorite,
     * qui ajoute/retire la chanson de la playlist en temps réel — même
     * mécanisme que le cœur de la page de lecture (PlayerViewModel.toggleFavorite).
     */
    fun toggleFavourite(songId: Long) {
        viewModelScope.launch {
            val isFav = favouriteIds.value.contains(songId)
            log.i(TAG, "favori id=$songId : ${if (isFav) "retrait" else "ajout"}")
            favoritesPlaylistManager.syncFavorite(songId, isFav)
        }
    }

    /**
     * NOUVEAU — favoris pour UNE ou PLUSIEURS chansons (actions généralisées : sélection,
     * artiste, album, genre). [makeFavourite] = état voulu ; seules les chansons qui ne
     * sont pas déjà dans cet état sont modifiées (via [FavoritesPlaylistManager.syncFavorite],
     * donc la playlist "❤ Favoris" reste synchronisée, comme pour [toggleFavourite]).
     */
    fun setFavourites(songs: List<Song>, makeFavourite: Boolean) {
        if (songs.isEmpty()) return
        viewModelScope.launch {
            val favs = favouriteIds.value
            var changed = 0
            songs.forEach { s ->
                val isFav = s.id in favs
                if (isFav != makeFavourite) {
                    favoritesPlaylistManager.syncFavorite(s.id, isFav)
                    changed++
                }
            }
            log.i(
                TAG,
                "favoris en lot : ${if (makeFavourite) "ajout" else "retrait"} demandé pour ${songs.size} titre(s) → " +
                        "$changed modifié(s), ${songs.size - changed} déjà dans cet état — ${titles(songs)}",
            )
        }
    }

    /** Ajoute une chanson à la file de lecture — voir [addToQueue] (liste). */
    fun addToQueue(song: Song) = addToQueue(listOf(song))

    /**
     * Ajoute UNE ou PLUSIEURS chansons à la file de lecture (juste après la piste courante,
     * dans l'ordre fourni — "lire ensuite" successifs).
     *
     * NOUVEAU — si AUCUNE lecture n'est en cours ([PlaybackState.Idle] : rien de chargé,
     * ou lecture terminée/arrêtée — la PAUSE n'est PAS Idle), la lecture démarre sur la
     * PREMIÈRE chanson ajoutée ; les suivantes se rangent derrière elle dans la file.
     * Avant : l'ajout se faisait en silence dans une file que rien ne lisait.
     */
    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        val state = mediaConnection.playbackState.value
        if (state is PlaybackState.Idle) {
            val first = songs.first()
            log.i(
                TAG,
                "file d'attente : aucune lecture en cours (état=Idle) → démarrage sur " +
                        "'${first.displayTitle.take(40)}'(${first.id}) + ${songs.size - 1} titre(s) derrière — ${titles(songs)}",
            )
            mediaConnection.playSongs(songs = listOf(first), startIndex = 0, shuffleMode = null)
            songs.drop(1).forEach { mediaConnection.playNext(it) }
        } else {
            log.i(
                TAG,
                "file d'attente : ${songs.size} titre(s) ajouté(s) après la piste courante " +
                        "(état=${state::class.simpleName}) — ${titles(songs)}",
            )
            songs.forEach { mediaConnection.playNext(it) }
        }
    }
}

/**
 * Fostiva — Mémoire de l'interface de la page Audio (voir discussion — « retour » doit ramener
 * exactement où l'on était).
 *
 * [AudioScreen] quitte la composition dès qu'on ouvre un artiste, un album, la lecture… et ses états
 * locaux (position de défilement, genres dépliés) disparaissaient. Ils sont gardés ici, dans le
 * ViewModel : plain Kotlin + deux maps observables, rien d'Android. Pas de persistance sur disque
 * (l'app repart de zéro à chaque lancement).
 *
 * PILE DE POSITIONS : chaque entrée de la pile de navigation (FostivaApp › NavEntry) possède un identifiant unique.
 * Quand on QUITTE une entrée de la page Audio (ouverture d'un artiste / album / de la lecture, ou changement de
 * sous-onglet), un INSTANTANÉ est rangé sous cet identifiant : positions de défilement + genres dépliés / « Voir tout ».
 *  - bouton RETOUR : l'entrée retrouvée a son instantané → la page revient EXACTEMENT comme elle était ;
 *  - ARRIVÉE par un bouton (onglet du bas, sous-onglet) : la nouvelle entrée n'a pas d'instantané → page « propre »
 *    (genres repliés si le réglage est activé ; les positions de défilement restent celles de chaque sous-onglet).
 * Les instantanés des entrées dépilées sont purgés ([retainSnapshots]) : rien ne s'accumule.
 */
class AudioUiMemory {
    private val scroll = HashMap<String, IntArray>()

    fun scrollIndex(key: String): Int = scroll[key]?.get(0) ?: 0
    fun scrollOffset(key: String): Int = scroll[key]?.get(1) ?: 0
    fun saveScroll(key: String, index: Int, offset: Int) { scroll[key] = intArrayOf(index, offset) }

    /** Genres dépliés (absent = rétracté, comme avant) et genres affichés en entier (« Voir tout »). */
    val genreOpen = mutableStateMapOf<String, Boolean>()
    val genreFull = mutableStateMapOf<String, Boolean>()

    /** Replie tous les genres (et leur « Voir tout »). */
    fun collapseAllGenres() { genreOpen.clear(); genreFull.clear() }

    /** Artiste déplié dans la sous-page Artistes (un seul à la fois ; absent = replié). Même principe que les genres. */
    val artistOpen = mutableStateMapOf<String, Boolean>()

    /** Replie tous les artistes. */
    fun collapseAllArtists() { artistOpen.clear() }

    // ── Instantanés par entrée de la pile de navigation ───────────────────────

    private class Snapshot(val scroll: Map<String, IntArray>, val open: Set<String>, val full: Set<String>, val artists: Set<String>)

    private val snapshots = HashMap<Long, Snapshot>()

    /** Range l'état actuel (défilement + genres) sous l'identifiant de l'entrée de pile qu'on quitte. */
    fun saveSnapshot(entryId: Long) {
        snapshots[entryId] = Snapshot(
            scroll = scroll.mapValues { it.value.clone() },
            open   = genreOpen.filterValues { it }.keys.toSet(),
            full   = genreFull.filterValues { it }.keys.toSet(),
            artists = artistOpen.filterValues { it }.keys.toSet(),
        )
    }

    /** Résumé lisible d'un instantané, pour le journal (null si absent). */
    fun describeSnapshot(entryId: Long): String? = snapshots[entryId]?.let { s ->
        "défilement ${s.scroll.entries.sortedBy { it.key }.joinToString { "${it.key}=${it.value[0]}" }} · genres dépliés ${s.open.size} · « voir tout » ${s.full.size} · artistes dépliés ${s.artists.size}"
    }

    /** @return true si un instantané existait pour cette entrée (retour) et a été appliqué ; false = arrivée « propre ». */
    fun restoreSnapshot(entryId: Long): Boolean {
        val s = snapshots[entryId] ?: return false
        scroll.clear(); s.scroll.forEach { (k, v) -> scroll[k] = v.clone() }
        genreOpen.clear(); s.open.forEach { genreOpen[it] = true }
        genreFull.clear(); s.full.forEach { genreFull[it] = true }
        artistOpen.clear(); s.artists.forEach { artistOpen[it] = true }
        return true
    }

    /** Oublie les instantanés des entrées qui ne sont plus dans la pile. */
    fun retainSnapshots(aliveIds: Set<Long>) { snapshots.keys.retainAll(aliveIds) }
}