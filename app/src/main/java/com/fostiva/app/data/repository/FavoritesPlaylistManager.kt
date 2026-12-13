package com.fostiva.app.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Synchronisation Favoris ↔ Playlist "❤ Favoris"
 *
 * FIX : La version précédente appelait observePlaylistSummaries() (Flow)
 * au lieu de getAllPlaylistSummaries() (suspend) → l'appel collect() dans
 * un contexte non-suspend ne retournait jamais de valeur → la playlist
 * n'était jamais créée.
 *
 * Correction : utiliser getAllPlaylistSummaries() qui est une fonction
 * suspend retournant directement List<PlaylistSummary>.
 *
 * ════════════════════════════════════════════════════════════════════
 * CORRECTION — synchronisation dans les DEUX sens
 * ════════════════════════════════════════════════════════════════════
 * Avant : seul le sens cœur → playlist existait ([syncFavorite]). Ajouter une
 * chanson DIRECTEMENT dans la playlist "❤ Favoris" (sélecteur de playlist, comme pour
 * n'importe quelle playlist) l'y plaçait sans la marquer favorite : le cœur restait
 * vide et un "Ajouter aux favoris" ultérieur comptait la chanson comme à modifier.
 * Désormais, la playlist "❤ Favoris" reste le reflet exact des favoris :
 *  - [onSongsAddedToPlaylist]     : ajout direct dans la playlist → favori = true ;
 *  - [onSongRemovedFromPlaylist]  : retrait direct de la playlist → favori = false.
 * Appelées par PlaylistViewModel après chaque écriture playlist ; sans effet si la
 * playlist concernée n'est pas "❤ Favoris" (retournent null).
 */
@Singleton
class FavoritesPlaylistManager @Inject constructor(
    private val songRepository    : SongRepository,
    private val playlistRepository: PlaylistRepository,
) {
    companion object {
        const val FAVORITES_PLAYLIST_NAME = "❤ Favoris"
    }

    /**
     * Bascule l'état favori d'une chanson ET synchronise la playlist "❤ Favoris".
     * @return Nouvel état (true = maintenant en favoris).
     */
    suspend fun syncFavorite(songId: Long, currentState: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val newState   = songRepository.toggleFavorite(songId, currentState)
            val playlistId = getOrCreateFavoritesPlaylist()

            if (newState) {
                if (!playlistRepository.containsSong(playlistId, songId)) {
                    playlistRepository.appendSongToPlaylist(playlistId, songId)
                    Timber.d("FavoritesPlaylistManager : songId=$songId ajouté à $FAVORITES_PLAYLIST_NAME")
                }
            } else {
                playlistRepository.removeSongFromPlaylist(playlistId, songId)
                Timber.d("FavoritesPlaylistManager : songId=$songId retiré de $FAVORITES_PLAYLIST_NAME")
            }

            newState
        }

    /** Bilan de [addSongsToFavorites]. */
    class AddResult(val playlistId: Long, val newlyFavorite: Int, val alreadyFavorite: Int)

    /**
     * Ajoute [songIds] aux favoris (cœur + playlist "❤ Favoris", dans l'ordre donné), sans doublon ni retrait. Utilisé par l'import d'une
     * playlist dont le nom désigne les favoris (voir PlaylistImporter) : ses titres rejoignent les favoris au lieu de créer « Favoris (2) ».
     */
    suspend fun addSongsToFavorites(songIds: List<Long>): AddResult = withContext(Dispatchers.IO) {
        val playlistId = getOrCreateFavoritesPlaylist()
        val alreadyFavourite = songRepository.getFavoriteSongs().map { it.id }.toSet()
        var added = 0
        var already = 0
        songIds.distinct().forEach { id ->
            if (id in alreadyFavourite) already++ else { songRepository.setFavorite(id, true); added++ }
            if (!playlistRepository.containsSong(playlistId, id)) playlistRepository.appendSongToPlaylist(playlistId, id)
        }
        Timber.i("FavoritesPlaylistManager : import → $added nouveau(x) favori(s), $already déjà favori(s) sur ${songIds.distinct().size} titre(s) (playlistId=$playlistId)")
        AddResult(playlistId, added, already)
    }

    /**
     * Sens playlist → favoris, à l'AJOUT. À appeler après avoir ajouté [songIds] à
     * [playlistId]. Si c'est la playlist "❤ Favoris", marque ces chansons favorites
     * (celles qui ne le sont pas déjà ; la playlist, elle, contient déjà les chansons).
     *
     * @return null si [playlistId] n'est pas "❤ Favoris" (rien fait) ; sinon le nombre de
     *         chansons nouvellement marquées favorites.
     */
    suspend fun onSongsAddedToPlaylist(playlistId: Long, songIds: List<Long>): Int? =
        withContext(Dispatchers.IO) {
            if (!isFavoritesPlaylist(playlistId)) return@withContext null
            val alreadyFavourite = songRepository.getFavoriteSongs().map { it.id }.toSet()
            var changed = 0
            songIds.distinct().forEach { id ->
                if (id !in alreadyFavourite) {
                    songRepository.setFavorite(id, true)
                    changed++
                }
            }
            Timber.d("FavoritesPlaylistManager : ajout direct dans $FAVORITES_PLAYLIST_NAME → $changed/${songIds.size} marquée(s) favorite(s)")
            changed
        }

    /**
     * Sens playlist → favoris, au RETRAIT. À appeler après avoir retiré [songId] de
     * [playlistId]. Si c'est la playlist "❤ Favoris", la chanson n'est plus favorite.
     *
     * @return null si [playlistId] n'est pas "❤ Favoris" ; sinon true si la chanson
     *         était favorite et a été démarquée, false si elle ne l'était déjà plus.
     */
    suspend fun onSongRemovedFromPlaylist(playlistId: Long, songId: Long): Boolean? =
        withContext(Dispatchers.IO) {
            if (!isFavoritesPlaylist(playlistId)) return@withContext null
            val wasFavourite = songRepository.getFavoriteSongs().any { it.id == songId }
            if (wasFavourite) songRepository.setFavorite(songId, false)
            Timber.d("FavoritesPlaylistManager : retrait direct de $FAVORITES_PLAYLIST_NAME → songId=$songId démarquée=$wasFavourite")
            wasFavourite
        }

    /** true si [playlistId] est la playlist "❤ Favoris" (identifiée par son nom, comme [getOrCreateFavoritesPlaylist]). */
    private suspend fun isFavoritesPlaylist(playlistId: Long): Boolean =
        playlistRepository.findPlaylistById(playlistId)?.name == FAVORITES_PLAYLIST_NAME

    /**
     * Reconstruit entièrement la playlist "❤ Favoris" depuis les favoris en DB.
     * Utile au premier lancement ou après une mise à jour.
     */
    suspend fun rebuildFavoritesPlaylist() = withContext(Dispatchers.IO) {
        val playlistId    = getOrCreateFavoritesPlaylist()
        val favoriteSongs = songRepository.getFavoriteSongs()
        favoriteSongs.forEach { song ->
            if (!playlistRepository.containsSong(playlistId, song.id)) {
                playlistRepository.appendSongToPlaylist(playlistId, song.id)
            }
        }
        Timber.i("FavoritesPlaylistManager : playlist reconstruite avec ${favoriteSongs.size} pistes")
    }

    /**
     * Retourne l'ID de la playlist "❤ Favoris", en la créant si elle n'existe pas.
     *
     * FIX : utilise getAllPlaylistSummaries() (suspend) plutôt que
     * observePlaylistSummaries() (Flow) pour éviter le blocage.
     */
    private suspend fun getOrCreateFavoritesPlaylist(): Long {
        val allPlaylists = playlistRepository.getAllPlaylistSummaries()
        val existing     = allPlaylists.find { it.name == FAVORITES_PLAYLIST_NAME }
        if (existing != null) return existing.id

        val newId = playlistRepository.createPlaylist(FAVORITES_PLAYLIST_NAME)
        Timber.i("FavoritesPlaylistManager : playlist '$FAVORITES_PLAYLIST_NAME' créée (id=$newId)")
        return newId
    }
}