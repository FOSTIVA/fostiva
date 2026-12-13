package com.fostiva.app.data.repository

import com.fostiva.app.data.dao.PlayHistoryDao
import com.fostiva.app.data.dao.SongPlayCount
import com.fostiva.app.data.entity.PlayHistoryEntity
import com.fostiva.app.data.entity.toDomainList
import com.fostiva.app.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Repository : Historique de lecture
 *
 * Enregistre chaque écoute et expose les pistes récentes.
 * Utilisé par :
 *   - [AudioViewModel] → section "Récemment joué"
 *   - [FostivaAutoMusicService] → racine Android Auto "Récents"
 *   - [SmartQueueBuilder] → pondération par fréquence d'écoute
 */
@Singleton
class PlayHistoryRepository @Inject constructor(
    private val historyDao: PlayHistoryDao,
) {
    // ── Observations ──────────────────────────────────────────────────

    fun observeRecentSongs(limit: Int = 50): Flow<List<Song>> =
        historyDao.observeRecentSongs(limit).map { it.toDomainList() }

    // ── Lectures ──────────────────────────────────────────────────────

    suspend fun getRecentSongs(limit: Int = 20): List<Song> = withContext(Dispatchers.IO) {
        historyDao.getRecentSongs(limit).toDomainList()
    }

    suspend fun getLastPlayedAt(songId: Long): Long? = withContext(Dispatchers.IO) {
        historyDao.getLastPlayedAt(songId)
    }

    suspend fun getPlayCount(songId: Long): Int = withContext(Dispatchers.IO) {
        historyDao.getPlayCount(songId)
    }

    suspend fun getTopSongIds(limit: Int = 200): List<SongPlayCount> = withContext(Dispatchers.IO) {
        historyDao.getTopSongIds(limit)
    }

    // ── Écritures ─────────────────────────────────────────────────────

    /**
     * Enregistre une écoute.
     * Appelle automatiquement [pruneOldHistory] pour respecter
     * la limite [PlayHistoryDao.MAX_HISTORY_SIZE].
     *
     * Doit être appelé depuis [FostivaMediaService] après 30 secondes
     * de lecture continue.
     *
     * @param songId        ID de la piste écoutée.
     * @param listenedMs    Durée écoutée en ms avant skip / fin.
     */
    suspend fun recordPlay(songId: Long) = withContext(Dispatchers.IO) {
        historyDao.insertEntry(
            PlayHistoryEntity(
                songId   = songId,
                playedAt = System.currentTimeMillis(),
                source   = "MANUAL",
            )
        )
        historyDao.pruneOldHistory()
    }

    suspend fun clearHistory() = withContext(Dispatchers.IO) {
        historyDao.clearHistory()
    }

    suspend fun deleteHistoryForSong(songId: Long) = withContext(Dispatchers.IO) {
        historyDao.deleteHistoryForSong(songId)
    }
}