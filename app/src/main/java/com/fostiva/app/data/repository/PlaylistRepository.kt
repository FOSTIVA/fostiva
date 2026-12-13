package com.fostiva.app.data.repository

import com.fostiva.app.data.dao.PlaylistDao
import com.fostiva.app.data.dao.PlaylistSummary
import com.fostiva.app.data.entity.toDomain
import com.fostiva.app.data.entity.toDomainList
import com.fostiva.app.data.entity.toEntity
import com.fostiva.app.data.model.Playlist
import com.fostiva.app.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Repository : Playlists
 *
 * Toutes les opérations playlist passent par ce repository.
 * Les [Flow] sont collectés dans [PlaylistViewModel].
 *
 * CORRECTIF (portabilité RGPD) : l'ancienne `exportToM3u` a été retirée. Elle produisait un texte que l'écran
 * ne sauvegardait jamais (callback vide dans PlaylistsScreen) et écrivait des chemins absolus. L'export et
 * l'import de playlists vivent désormais dans le package `portability`
 * ([com.fostiva.app.portability.PlaylistExporter] / [com.fostiva.app.portability.PlaylistImporter]).
 */
@Singleton
class PlaylistRepository @Inject constructor(
    private val playlistDao: PlaylistDao,
) {
    // ── Observations ──────────────────────────────────────────────────

    fun observePlaylistSummaries(): Flow<List<PlaylistSummary>> =
        playlistDao.observePlaylistSummaries()

    fun observeSongsForPlaylist(playlistId: Long): Flow<List<Song>> =
        playlistDao.observeSongsForPlaylist(playlistId).map { it.toDomainList() }

    // ── Lectures ponctuelles ──────────────────────────────────────────

    /** Pour FavoritesPlaylistManager : lecture ponctuelle de toutes les playlists. */
    suspend fun getAllPlaylistSummaries() = withContext(Dispatchers.IO) {
        playlistDao.getAllPlaylistSummaries()
    }

    suspend fun findPlaylistById(id: Long): Playlist? = withContext(Dispatchers.IO) {
        playlistDao.findById(id)?.toDomain()
    }

    suspend fun getSongsForPlaylist(playlistId: Long): List<Song> = withContext(Dispatchers.IO) {
        playlistDao.getSongsForPlaylist(playlistId).toDomainList()
    }

    suspend fun containsSong(playlistId: Long, songId: Long): Boolean = withContext(Dispatchers.IO) {
        playlistDao.containsSong(playlistId, songId)
    }

    // ── Écritures ─────────────────────────────────────────────────────

    /**
     * Crée une nouvelle playlist.
     * @return ID de la playlist créée.
     */
    suspend fun createPlaylist(name: String): Long = withContext(Dispatchers.IO) {
        playlistDao.insertPlaylist(Playlist(name = name).toEntity())
    }

    suspend fun renamePlaylist(playlistId: Long, newName: String) = withContext(Dispatchers.IO) {
        playlistDao.renamePlaylist(playlistId, newName)
    }

    suspend fun deletePlaylist(playlistId: Long) = withContext(Dispatchers.IO) {
        playlistDao.deletePlaylist(playlistId)
    }

    suspend fun duplicatePlaylist(sourceId: Long, newName: String): Long = withContext(Dispatchers.IO) {
        playlistDao.duplicatePlaylist(sourceId, newName)
    }

    suspend fun appendSongToPlaylist(playlistId: Long, songId: Long) = withContext(Dispatchers.IO) {
        playlistDao.appendSongToPlaylist(playlistId, songId)
    }

    suspend fun appendSongsToPlaylist(playlistId: Long, songIds: List<Long>) = withContext(Dispatchers.IO) {
        playlistDao.appendSongsToPlaylist(playlistId, songIds)
    }

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long) = withContext(Dispatchers.IO) {
        playlistDao.removeSongFromPlaylist(playlistId, songId)
    }

    suspend fun reorderSong(playlistId: Long, songId: Long, newPosition: Int) = withContext(Dispatchers.IO) {
        playlistDao.reorderSong(playlistId, songId, newPosition)
    }

    /** Enregistre l'ordre choisi par glisser-déposer (pistes affichées, dans leur nouvel ordre). false = refusé. */
    suspend fun applyVisibleOrder(playlistId: Long, orderedSongIds: List<Long>): Boolean = withContext(Dispatchers.IO) {
        playlistDao.applyVisibleOrder(playlistId, orderedSongIds)
    }
}