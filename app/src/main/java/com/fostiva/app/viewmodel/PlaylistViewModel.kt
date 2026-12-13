package com.fostiva.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.data.dao.PlaylistSummary
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.FavoritesPlaylistManager
import com.fostiva.app.data.repository.PlaylistRepository
import com.fostiva.app.ui.player.PlayerUiLog
import com.fostiva.app.util.ArtworkReloader
import com.fostiva.app.util.AudioLibraryIndex
import com.fostiva.app.util.AudioSort
import com.fostiva.app.util.UiState
import com.fostiva.app.util.asUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel — Onglet Playlists
 *
 * Ajout : [createPlaylistAndAdd] — crée une playlist et y ajoute immédiatement
 * une chanson (utilisé par [PlaylistPickerSheet] lors de la création à la volée).
 *
 * NOUVEAU (actions généralisées) : [createPlaylistAndAdd] accepte aussi une LISTE de
 * chansons ; [addSongsToPlaylist] émet maintenant l'événement et journalise. Toutes
 * les écritures sont tracées dans le fichier de logs commun ([PlayerUiLog], catégorie UI).
 *
 * CORRECTIF (portabilité RGPD) : renommage, suppression, duplication, retrait et réordonnancement sont maintenant
 * journalisés eux aussi (le contexte d'un export/import dépend de l'état des playlists), et l'ancienne
 * `exportToM3u` (sans effet réel) est retirée : voir [PlaylistPortViewModel].
 *
 * CORRECTION favoris : tout ajout/retrait fait DIRECTEMENT dans la playlist "❤ Favoris"
 * met aussi à jour le tag favori de la chanson (voir [syncFavouriteFlagAfterAdd] et
 * [FavoritesPlaylistManager.onSongsAddedToPlaylist]) — la playlist reste le reflet des favoris.
 */
@HiltViewModel
class PlaylistViewModel @Inject constructor(
    private val playlistRepository: PlaylistRepository,
    private val favoritesPlaylistManager: FavoritesPlaylistManager,
    private val log: PlayerUiLog,
    // AJOUT — « tirer vers le bas » dans une playlist : rechargement des pochettes (même code que la page Audio).
    private val artworkReloader: ArtworkReloader,
) : ViewModel() {

    private companion object {
        const val TAG = "PlaylistVM"

        /** Durée minimale d'affichage de l'indicateur « tirer pour actualiser » (le rechargement seul est presque instantané). */
        const val ARTWORK_REFRESH_MIN_MS = 600L
    }

    private val _isRefreshingArtwork = MutableStateFlow(false)

    /** true pendant le rechargement des pochettes demandé par le geste « tirer vers le bas » (indicateur de l'écran playlist). */
    val isRefreshingArtwork: StateFlow<Boolean> = _isRefreshingArtwork.asStateFlow()

    /** Geste « tirer vers le bas » dans une playlist : recharge les pochettes des morceaux de la playlist affichée. */
    fun refreshArtwork() {
        if (_isRefreshingArtwork.value) {
            log.i(TAG, "rechargement des pochettes ignoré : déjà en cours")
            return
        }
        val playlistId = _selectedPlaylistId.value
        val songs = songsForSelectedPlaylist.value
        _isRefreshingArtwork.value = true
        viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            log.i(TAG, "geste « tirer vers le bas » — playlist id=$playlistId : rechargement des pochettes de ${songs.size} morceau(x)")
            try {
                artworkReloader.reload(songs, "playlist id=$playlistId")
                val remaining = ARTWORK_REFRESH_MIN_MS - (System.currentTimeMillis() - t0)
                if (remaining > 0) delay(remaining)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.e(TAG, "rechargement des pochettes : erreur — ${e.localizedMessage}", e)
            } finally {
                _isRefreshingArtwork.value = false
                log.i(TAG, "rechargement des pochettes terminé en ${System.currentTimeMillis() - t0} ms (playlist id=$playlistId)")
            }
        }
    }

    /** Après un ajout dans [playlistId] : si c'est "❤ Favoris", marque les chansons favorites (+ log). */
    private suspend fun syncFavouriteFlagAfterAdd(playlistId: Long, songIds: List<Long>) {
        val flagged = favoritesPlaylistManager.onSongsAddedToPlaylist(playlistId, songIds) ?: return
        log.i(
            TAG,
            "synchro favoris : ajout direct dans « ${FavoritesPlaylistManager.FAVORITES_PLAYLIST_NAME} » (id=$playlistId) → " +
                    "$flagged titre(s) marqué(s) favori(s) sur ${songIds.size} ajouté(s) (ids=${songIds.take(15).joinToString(",")})",
        )
    }

    // ── Liste des playlists ───────────────────────────────────────────────────

    val playlists: StateFlow<UiState<List<PlaylistSummary>>> = playlistRepository
        .observePlaylistSummaries()
        .asUiState("playlists")
        .stateIn(
            scope        = viewModelScope,
            started      = SharingStarted.WhileSubscribed(5_000),
            initialValue = UiState.Loading,
        )

    // ── Playlist sélectionnée (détail) ────────────────────────────────────────

    private val _selectedPlaylistId = MutableStateFlow<Long?>(null)
    val selectedPlaylistId: StateFlow<Long?> = _selectedPlaylistId.asStateFlow()

    fun selectPlaylist(id: Long)  { _selectedPlaylistId.value = id }
    fun clearSelection()          { _selectedPlaylistId.value = null }

    @OptIn(ExperimentalCoroutinesApi::class)
    val songsForSelectedPlaylist: StateFlow<List<Song>> = _selectedPlaylistId
        .flatMapLatest { id ->
            if (id != null) playlistRepository.observeSongsForPlaylist(id)
            else flowOf(emptyList())
        }
        .stateIn(
            scope        = viewModelScope,
            started      = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    // ── Tri d'une playlist (AFFICHAGE seulement : l'ordre enregistré de la playlist ne change pas) ──
    //
    // NOUVEAU (voir discussion — tri dans une playlist). Un réglage par playlist, gardé tant que l'app
    // tourne (survit à l'aller-retour vers un artiste, un album, la lecture…). Par défaut
    // [AudioSort.PLAYLIST_DEFAULT] : l'ordre propre de la playlist, donc rien ne bouge sans action.
    // « Lecture » et le tap sur une piste jouent la liste triée, dans l'ordre affiché.

    private val _sorts = MutableStateFlow<Map<Long, AudioSort>>(emptyMap())
    val sorts: StateFlow<Map<Long, AudioSort>> = _sorts.asStateFlow()

    fun setSort(playlistId: Long, sort: AudioSort) {
        val old = _sorts.value[playlistId] ?: AudioSort.PLAYLIST_DEFAULT
        if (old == sort) return
        _sorts.value = _sorts.value + (playlistId to sort)
        log.i(
            TAG,
            "tri de la playlist id=$playlistId : ${old.key.name.lowercase()} ${if (old.descending) "décroissant" else "croissant"} → " +
                    "${sort.key.name.lowercase()} ${if (sort.descending) "décroissant" else "croissant"}",
        )
    }

    /** Pistes de la playlist sélectionnée, dans l'ordre du tri choisi (calcul hors thread principal). */
    val sortedSongsForSelectedPlaylist: StateFlow<List<Song>> =
        combine(songsForSelectedPlaylist, _selectedPlaylistId, _sorts) { songs, id, sorts ->
            AudioLibraryIndex.sortSongs(songs, (id?.let { sorts[it] }) ?: AudioSort.PLAYLIST_DEFAULT)
        }
            .flowOn(Dispatchers.Default)
            .stateIn(
                scope        = viewModelScope,
                started      = SharingStarted.WhileSubscribed(5_000),
                initialValue = emptyList(),
            )

    // ── Événements one-shot ───────────────────────────────────────────────────

    private val _events = MutableStateFlow<PlaylistEvent?>(null)
    val events: StateFlow<PlaylistEvent?> = _events.asStateFlow()
    fun consumeEvent() { _events.value = null }

    // ── CRUD ──────────────────────────────────────────────────────────────────

    fun createPlaylist(name: String) {
        viewModelScope.launch {
            val id = playlistRepository.createPlaylist(name.trim())
            _events.value = PlaylistEvent.Created(id, name)
        }
    }

    /**
     * Crée une playlist et y ajoute immédiatement [song].
     * Utilisé par [PlaylistPickerSheet] lors de la création à la volée.
     */
    fun createPlaylistAndAdd(name: String, song: Song) = createPlaylistAndAdd(name, listOf(song))

    /** Version "plusieurs chansons" (sélection, artiste, album, genre). */
    fun createPlaylistAndAdd(name: String, songs: List<Song>) {
        viewModelScope.launch {
            val id = playlistRepository.createPlaylist(name.trim())
            playlistRepository.appendSongsToPlaylist(id, songs.map { it.id })
            log.i(TAG, "playlist « ${name.trim()} » créée (id=$id) avec ${songs.size} titre(s)")
            syncFavouriteFlagAfterAdd(id, songs.map { it.id })
            _events.value = PlaylistEvent.Created(id, name)
        }
    }

    fun renamePlaylist(playlistId: Long, newName: String) {
        viewModelScope.launch {
            playlistRepository.renamePlaylist(playlistId, newName.trim())
            log.i(TAG, "playlist id=$playlistId renommée en « ${newName.trim()} »")
        }
    }

    fun deletePlaylist(playlistId: Long, playlistName: String) {
        viewModelScope.launch {
            playlistRepository.deletePlaylist(playlistId)
            log.i(TAG, "playlist « $playlistName » (id=$playlistId) supprimée")
            _events.value = PlaylistEvent.Deleted(playlistName)
        }
    }

    fun duplicatePlaylist(sourceId: Long, newName: String) {
        viewModelScope.launch {
            val newId = playlistRepository.duplicatePlaylist(sourceId, newName)
            log.i(TAG, "playlist id=$sourceId dupliquée en « $newName » (id=$newId)")
            _events.value = PlaylistEvent.Duplicated(newId, newName)
        }
    }

    fun addSongToPlaylist(playlistId: Long, song: Song) {
        viewModelScope.launch {
            playlistRepository.appendSongToPlaylist(playlistId, song.id)
            val name = (playlists.value as? UiState.Success)
                ?.data?.firstOrNull { it.id == playlistId }?.name ?: ""
            log.i(TAG, "ajout de '${song.displayTitle.take(40)}'(${song.id}) à la playlist « $name » (id=$playlistId)")
            syncFavouriteFlagAfterAdd(playlistId, listOf(song.id))
            _events.value = PlaylistEvent.SongAdded(song.displayTitle, name)
        }
    }

    fun addSongsToPlaylist(playlistId: Long, songIds: List<Long>) {
        viewModelScope.launch {
            playlistRepository.appendSongsToPlaylist(playlistId, songIds)
            val name = (playlists.value as? UiState.Success)
                ?.data?.firstOrNull { it.id == playlistId }?.name ?: ""
            log.i(TAG, "ajout de ${songIds.size} titre(s) à la playlist « $name » (id=$playlistId) — les doublons sont ignorés par la base")
            syncFavouriteFlagAfterAdd(playlistId, songIds)
            _events.value = PlaylistEvent.SongAdded("${songIds.size} titres", name)
        }
    }

    fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        viewModelScope.launch {
            playlistRepository.removeSongFromPlaylist(playlistId, songId)
            log.i(TAG, "titre id=$songId retiré de la playlist id=$playlistId")
            // Retrait direct de "❤ Favoris" → la chanson n'est plus favorite (null = autre playlist, rien à faire)
            favoritesPlaylistManager.onSongRemovedFromPlaylist(playlistId, songId)?.let { unflagged ->
                log.i(
                    TAG,
                    "synchro favoris : retrait direct de « ${FavoritesPlaylistManager.FAVORITES_PLAYLIST_NAME} » → " +
                            "id=$songId ${if (unflagged) "n'est plus favori" else "n'était déjà plus favori"}",
                )
            }
        }
    }

    /**
     * Glisser-déposer dans l'écran de la playlist : enregistre le nouvel ordre (devient l'ordre de la playlist, donc
     * conservé à la réouverture et utilisé par « Lecture »). [orderedSongIds] = pistes affichées, dans le nouvel ordre.
     */
    fun saveOrder(playlistId: Long, orderedSongIds: List<Long>, movedSongId: Long, from: Int, to: Int) {
        viewModelScope.launch {
            val ok = playlistRepository.applyVisibleOrder(playlistId, orderedSongIds)
            if (ok) {
                log.i(TAG, "ordre enregistré — playlist id=$playlistId : titre id=$movedSongId déplacé de la position $from à $to (${orderedSongIds.size} titre(s) affichés)")
            } else {
                log.w(TAG, "ordre REFUSÉ — playlist id=$playlistId : la liste affichée (${orderedSongIds.size} titre(s)) ne correspond plus au contenu de la playlist ; rien n'a été modifié")
            }
        }
    }

    fun reorderSong(playlistId: Long, songId: Long, newPosition: Int) {
        viewModelScope.launch {
            playlistRepository.reorderSong(playlistId, songId, newPosition)
            log.i(TAG, "titre id=$songId déplacé en position $newPosition dans la playlist id=$playlistId")
        }
    }
}

// ── Événements ────────────────────────────────────────────────────────────────

sealed class PlaylistEvent {
    data class Created(val id: Long, val name: String)                      : PlaylistEvent()
    data class Deleted(val name: String)                                    : PlaylistEvent()
    data class Duplicated(val id: Long, val name: String)                   : PlaylistEvent()
    data class SongAdded(val songName: String, val playlistName: String)    : PlaylistEvent()
}