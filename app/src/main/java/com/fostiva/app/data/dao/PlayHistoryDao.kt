package com.fostiva.app.data.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.data.entity.PlayHistoryEntity
import com.fostiva.app.data.entity.SongEntity
import kotlinx.coroutines.flow.Flow

/**
 * Fostiva — DAO : Table `play_history`
 *
 * Enregistre les écoutes pour :
 *   - L'affichage "Récemment joué" (onglet Audio, Android Auto)
 *   - La pondération Smart Shuffle (fréquence d'écoute)
 *
 * La taille de la table est bornée à [MAX_HISTORY_SIZE] entrées.
 * [pruneOldHistory] est appelé après chaque insert dans [PlayHistoryRepository].
 */
@Dao
interface PlayHistoryDao {

    companion object {
        /** Nombre maximum d'entrées conservées en DB. */
        const val MAX_HISTORY_SIZE = 500
    }

    // ── Lecture ────────────────────────────────────────────────────────

    /**
     * Pistes récemment jouées, dédupliquées par piste (dernière écoute).
     * Jointure avec `songs` pour récupérer les métadonnées complètes.
     * Utilisé dans l'onglet Audio → Historique.
     */
    @Query("""
        SELECT s.*
        FROM songs s
        INNER JOIN (
            SELECT song_id, MAX(played_at) AS last_played
            FROM play_history
            GROUP BY song_id
        ) recent ON s.id = recent.song_id
        WHERE s.is_missing = 0
        ORDER BY recent.last_played DESC
        LIMIT :limit
    """)
    fun observeRecentSongs(limit: Int = 50): Flow<List<SongEntity>>

    /**
     * Version suspend (lecture ponctuelle — ex: Android Auto root).
     */
    @Query("""
        SELECT s.*
        FROM songs s
        INNER JOIN (
            SELECT song_id, MAX(played_at) AS last_played
            FROM play_history
            GROUP BY song_id
        ) recent ON s.id = recent.song_id
        WHERE s.is_missing = 0
        ORDER BY recent.last_played DESC
        LIMIT :limit
    """)
    suspend fun getRecentSongs(limit: Int = 20): List<SongEntity>

    /**
     * Timestamp de la dernière écoute d'une piste.
     * Retourne null si la piste n'a jamais été jouée.
     */
    @Query("SELECT MAX(played_at) FROM play_history WHERE song_id = :songId")
    suspend fun getLastPlayedAt(songId: Long): Long?

    /**
     * Nombre d'écoutes d'une piste (score de popularité pour Smart Shuffle).
     */
    @Query("SELECT COUNT(*) FROM play_history WHERE song_id = :songId")
    suspend fun getPlayCount(songId: Long): Int

    /**
     * Top pistes par nombre d'écoutes (utilisé par Smart Shuffle
     * pour pondérer les recommandations).
     * Retourne (songId, playCount) limité à [limit] entrées.
     */
    @Query("""
        SELECT song_id, COUNT(*) AS play_count
        FROM play_history
        GROUP BY song_id
        ORDER BY play_count DESC
        LIMIT :limit
    """)
    suspend fun getTopSongIds(limit: Int = 200): List<SongPlayCount>

    /**
     * Toutes les entrées brutes d'historique pour une piste donnée.
     * Utilisé par l'écran "Informations sur la piste" (Phase 4).
     */
    @Query("SELECT * FROM play_history WHERE song_id = :songId ORDER BY played_at DESC")
    suspend fun getHistoryForSong(songId: Long): List<PlayHistoryEntity>

    /** Nombre total d'entrées (pour affichage dans les préférences). */
    @Query("SELECT COUNT(*) FROM play_history")
    suspend fun getTotalEntryCount(): Int

    // ── Écriture ──────────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntry(entry: PlayHistoryEntity)

    /**
     * Supprime les entrées les plus anciennes pour rester sous [MAX_HISTORY_SIZE].
     * Appelé systématiquement après [insertEntry] dans [PlayHistoryRepository].
     */
    @Query("""
        DELETE FROM play_history
        WHERE id NOT IN (
            SELECT id FROM play_history
            ORDER BY played_at DESC
            LIMIT $MAX_HISTORY_SIZE
        )
    """)
    suspend fun pruneOldHistory()

    /** Effacer tout l'historique (option dans les préférences). */
    @Query("DELETE FROM play_history")
    suspend fun clearHistory()

    /** Supprimer les entrées d'une piste spécifique. */
    @Query("DELETE FROM play_history WHERE song_id = :songId")
    suspend fun deleteHistoryForSong(songId: Long)
}

// ── Projection SQL ────────────────────────────────────────────────────────

/** Nombre d'écoutes par piste (Smart Shuffle weighting). */
data class SongPlayCount(
    @ColumnInfo(name = "song_id")    val songId: Long,
    @ColumnInfo(name = "play_count") val playCount: Int,
)