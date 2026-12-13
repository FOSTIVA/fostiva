package com.fostiva.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.data.dao.AlbumSummary
import com.fostiva.app.data.dao.ArtistSummary
import com.fostiva.app.data.dao.GenreSummary
import com.fostiva.app.data.model.ScanResult
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.PlayHistoryRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.scanner.LibraryScanner
import com.fostiva.app.util.UiState
import com.fostiva.app.util.asUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Fostiva — ViewModel : Onglet Audio (bibliothèque)
 *
 * Fournit :
 *   - Pistes / Artistes / Albums / Genres (4 sous-onglets)
 *   - Recherche full-text avec debounce 300 ms
 *   - Historique "Récemment joué"
 *   - Progression et résultat du scan
 */
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val songRepository: SongRepository,
    private val playHistoryRepository: PlayHistoryRepository,
    private val libraryScanner: LibraryScanner,
) : ViewModel() {

    // ── Requête de recherche ──────────────────────────────────────────

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    fun setSearchQuery(query: String) { _searchQuery.value = query }
    fun clearSearch() { _searchQuery.value = "" }

    // ── Pistes ───────────────────────────────────────────────────────

    /**
     * Toutes les pistes, ou résultats de recherche si [searchQuery] non vide.
     * Debounce 300 ms pour ne pas interroger la DB à chaque frappe.
     */
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val songs: StateFlow<UiState<List<Song>>> = _searchQuery
        .debounce(300)
        .flatMapLatest { query ->
            if (query.isBlank()) songRepository.observeAllSongs()
            else                 songRepository.searchSongs(query)
        }
        .asUiState("songs")
        .stateIn(
            scope        = viewModelScope,
            started      = SharingStarted.WhileSubscribed(5_000),
            initialValue = UiState.Loading,
        )

    // ── Artistes ──────────────────────────────────────────────────────

    val artists: StateFlow<UiState<List<ArtistSummary>>> = songRepository
        .observeArtistSummaries()
        .asUiState("artists")
        .stateIn(
            scope        = viewModelScope,
            started      = SharingStarted.WhileSubscribed(5_000),
            initialValue = UiState.Loading,
        )

    // ── Albums ────────────────────────────────────────────────────────

    val albums: StateFlow<UiState<List<AlbumSummary>>> = songRepository
        .observeAlbumSummaries()
        .asUiState("albums")
        .stateIn(
            scope        = viewModelScope,
            started      = SharingStarted.WhileSubscribed(5_000),
            initialValue = UiState.Loading,
        )

    // ── Genres ────────────────────────────────────────────────────────

    val genres: StateFlow<UiState<List<GenreSummary>>> = songRepository
        .observeGenreSummaries()
        .asUiState("genres")
        .stateIn(
            scope        = viewModelScope,
            started      = SharingStarted.WhileSubscribed(5_000),
            initialValue = UiState.Loading,
        )

    // ── Pistes d'un artiste / album / genre ───────────────────────────

    private val _selectedArtist = MutableStateFlow<String?>(null)
    private val _selectedAlbum  = MutableStateFlow<String?>(null)
    private val _selectedGenre  = MutableStateFlow<String?>(null)

    fun selectArtist(artist: String) { _selectedArtist.value = artist }
    fun selectAlbum(album: String)   { _selectedAlbum.value  = album  }
    fun selectGenre(genre: String)   { _selectedGenre.value  = genre  }

    @OptIn(ExperimentalCoroutinesApi::class)
    val songsForArtist: StateFlow<List<Song>> = _selectedArtist
        .flatMapLatest { artist ->
            if (artist != null) songRepository.observeSongsByArtist(artist)
            else kotlinx.coroutines.flow.flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val songsForAlbum: StateFlow<List<Song>> = _selectedAlbum
        .flatMapLatest { album ->
            if (album != null) songRepository.observeSongsByAlbum(album)
            else kotlinx.coroutines.flow.flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val songsForGenre: StateFlow<List<Song>> = _selectedGenre
        .flatMapLatest { genre ->
            if (genre != null) songRepository.observeSongsByGenre(genre)
            else kotlinx.coroutines.flow.flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ── Historique ────────────────────────────────────────────────────

    val recentSongs: StateFlow<List<Song>> = playHistoryRepository
        .observeRecentSongs(limit = 50)
        .stateIn(
            scope        = viewModelScope,
            started      = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    // ── Scan ──────────────────────────────────────────────────────────

    private val _scanState = MutableStateFlow<ScanResult?>(null)
    val scanState: StateFlow<ScanResult?> = _scanState.asStateFlow()

    init {
        // Observer les résultats du scan
        viewModelScope.launch {
            libraryScanner.scanResults.collect { result ->
                _scanState.value = result
            }
        }
    }

    fun startScan(force: Boolean = false) {
        libraryScanner.scan(force)
    }

    val isScanRunning: Boolean
        get() = libraryScanner.isScanning

    // ── Nombre de pistes ─────────────────────────────────────────────

    val songCount: StateFlow<Int> = songRepository
        .observeSongCount()
        .stateIn(
            scope        = viewModelScope,
            started      = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0,
        )

    // ── Favori (rapide toggle depuis une liste) ───────────────────────

    fun toggleFavorite(song: Song) {
        viewModelScope.launch {
            songRepository.toggleFavorite(song.id, song.isFavorite)
        }
    }
}
