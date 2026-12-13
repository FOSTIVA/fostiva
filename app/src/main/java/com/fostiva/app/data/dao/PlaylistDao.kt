package com.fostiva.app.data.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.fostiva.app.data.entity.PlaylistEntity
import com.fostiva.app.data.entity.PlaylistSongCrossRef
import com.fostiva.app.data.entity.SongEntity
import kotlinx.coroutines.flow.Flow

/**
 * Fostiva — DAO : Tables `playlists` + `playlist_songs`
 *
 * Toutes les requêtes de lecture émettent un [Flow].
 * Les opérations multi-étapes (ex: [reorderSong]) sont annotées
 * [@Transaction] pour garantir l'atomicité.
 */
@Dao
interface PlaylistDao {

    // ── Lecture : Playlists ────────────────────────────────────────────

    /** Toutes les playlists, triées par date de modification décroissante. */
    @Query("SELECT * FROM playlists ORDER BY updated_at DESC")
    fun observeAllPlaylists(): Flow<List<PlaylistEntity>>

    /** Une playlist par son ID. */
    @Query("SELECT * FROM playlists WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): PlaylistEntity?

    /** Recherche de playlist par nom (insensible à la casse). */
    @Query("SELECT * FROM playlists WHERE name LIKE '%' || :query || '%' ORDER BY name COLLATE NOCASE ASC")
    fun searchPlaylists(query: String): Flow<List<PlaylistEntity>>

    // ── Lecture : Pistes d'une playlist ──────────────────────────────

    /**
     * Pistes d'une playlist dans l'ordre défini par [PlaylistSongCrossRef.position].
     * Utilise un JOIN explicite pour contrôler l'ordre (Room @Relation ne trie pas).
     */
    @Query("""
        SELECT s.*
        FROM songs s
        INNER JOIN playlist_songs ps ON s.id = ps.song_id
        WHERE ps.playlist_id = :playlistId
          AND s.is_missing = 0
        ORDER BY ps.position ASC
    """)
    fun observeSongsForPlaylist(playlistId: Long): Flow<List<SongEntity>>

    /** Version suspend (lecture ponctuelle — ex: export M3U). */
    @Query("""
        SELECT s.*
        FROM songs s
        INNER JOIN playlist_songs ps ON s.id = ps.song_id
        WHERE ps.playlist_id = :playlistId
          AND s.is_missing = 0
        ORDER BY ps.position ASC
    """)
    suspend fun getSongsForPlaylist(playlistId: Long): List<SongEntity>

    /** Nombre de pistes dans une playlist. */
    @Query("SELECT COUNT(*) FROM playlist_songs WHERE playlist_id = :playlistId")
    suspend fun getSongCount(playlistId: Long): Int

    /** Position maximale dans une playlist (pour append). */
    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_songs WHERE playlist_id = :playlistId")
    suspend fun getMaxPosition(playlistId: Long): Int

    /** True si une piste est déjà dans une playlist. */
    @Query("SELECT COUNT(*) > 0 FROM playlist_songs WHERE playlist_id = :playlistId AND song_id = :songId")
    suspend fun containsSong(playlistId: Long, songId: Long): Boolean

    /**
     * Résumé enrichi de toutes les playlists :
     * (id, name, songCount, totalDurationMs, artworkPath de la 1re piste).
     */
    @Query("""
        SELECT
            p.id,
            p.name,
            p.created_at,
            p.updated_at,
            COUNT(ps.song_id)      AS song_count,
            COALESCE(SUM(s.duration_ms), 0) AS total_duration_ms,
            (
                SELECT s2.artwork_path
                FROM playlist_songs ps2
                INNER JOIN songs s2 ON ps2.song_id = s2.id
                WHERE ps2.playlist_id = p.id
                ORDER BY ps2.position ASC
                LIMIT 1
            ) AS artwork_path
        FROM playlists p
        LEFT JOIN playlist_songs ps ON p.id = ps.playlist_id
        LEFT JOIN songs s ON ps.song_id = s.id AND s.is_missing = 0
        GROUP BY p.id
        ORDER BY p.updated_at DESC
    """)
    fun observePlaylistSummaries(): Flow<List<PlaylistSummary>>

    /** Version suspend pour lecture ponctuelle (ex: FavoritesPlaylistManager). */
    @Query("""
        SELECT
            p.id,
            p.name,
            p.created_at,
            p.updated_at,
            COUNT(ps.song_id)      AS song_count,
            COALESCE(SUM(s.duration_ms), 0) AS total_duration_ms,
            (
                SELECT s2.artwork_path
                FROM playlist_songs ps2
                INNER JOIN songs s2 ON ps2.song_id = s2.id
                WHERE ps2.playlist_id = p.id
                ORDER BY ps2.position ASC
                LIMIT 1
            ) AS artwork_path
        FROM playlists p
        LEFT JOIN playlist_songs ps ON p.id = ps.playlist_id
        LEFT JOIN songs s ON ps.song_id = s.id AND s.is_missing = 0
        GROUP BY p.id
        ORDER BY p.updated_at DESC
    """)
    suspend fun getAllPlaylistSummaries(): List<PlaylistSummary>

    // ── Écriture : Playlists ──────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Update
    suspend fun updatePlaylist(playlist: PlaylistEntity)

    @Query("UPDATE playlists SET name = :name, updated_at = :updatedAt WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    /** Touch updated_at sans modifier le contenu (ex: après réorganisation). */
    @Query("UPDATE playlists SET updated_at = :updatedAt WHERE id = :id")
    suspend fun touchPlaylist(id: Long, updatedAt: Long = System.currentTimeMillis())

    // ── Écriture : Pistes d'une playlist ─────────────────────────────

    /**
     * Ajoute une piste à la fin d'une playlist.
     * [getMaxPosition] + 1 garantit l'ordre correct.
     */
    @Transaction
    suspend fun appendSongToPlaylist(playlistId: Long, songId: Long) {
        val nextPosition = getMaxPosition(playlistId) + 1
        insertCrossRef(
            PlaylistSongCrossRef(
                playlistId = playlistId,
                songId     = songId,
                position   = nextPosition,
            )
        )
        touchPlaylist(playlistId)
    }

    /**
     * Ajoute plusieurs pistes à la fin d'une playlist.
     */
    @Transaction
    suspend fun appendSongsToPlaylist(playlistId: Long, songIds: List<Long>) {
        val startPosition = getMaxPosition(playlistId) + 1
        val refs = songIds.mapIndexed { index, songId ->
            PlaylistSongCrossRef(
                playlistId = playlistId,
                songId     = songId,
                position   = startPosition + index,
            )
        }
        insertCrossRefs(refs)
        touchPlaylist(playlistId)
    }

    /**
     * Remplace TOUT le contenu d'une playlist par [songIds] (sans doublon, dans cet ordre) — atomique. Utilisé par l'import d'une
     * playlist qui met à jour une playlist locale existante (mode « remplacer »).
     */
    @Transaction
    suspend fun replaceSongs(playlistId: Long, songIds: List<Long>) {
        clearPlaylist(playlistId)
        insertCrossRefs(
            songIds.distinct().mapIndexed { index, songId ->
                PlaylistSongCrossRef(playlistId = playlistId, songId = songId, position = index)
            },
        )
        touchPlaylist(playlistId)
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCrossRef(ref: PlaylistSongCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCrossRefs(refs: List<PlaylistSongCrossRef>)

    @Query("DELETE FROM playlist_songs WHERE playlist_id = :playlistId AND song_id = :songId")
    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long)

    /** Supprime toutes les pistes d'une playlist (ex: avant remplacement complet). */
    @Query("DELETE FROM playlist_songs WHERE playlist_id = :playlistId")
    suspend fun clearPlaylist(playlistId: Long)

    /**
     * Réordonne une piste dans la playlist.
     * Stratégie : met à jour les positions de toutes les entrées concernées.
     *
     * @param playlistId    ID de la playlist.
     * @param songId        Piste à déplacer.
     * @param newPosition   Nouvelle position (0-based).
     */
    @Transaction
    suspend fun reorderSong(playlistId: Long, songId: Long, newPosition: Int) {
        val oldPosition = getSongPosition(playlistId, songId) ?: return
        if (oldPosition == newPosition) return

        if (newPosition > oldPosition) {
            shiftPositionsDown(playlistId, oldPosition + 1, newPosition)
        } else {
            shiftPositionsUp(playlistId, newPosition, oldPosition - 1)
        }
        setSongPosition(playlistId, songId, newPosition)
        touchPlaylist(playlistId)
    }

    /**
     * Identifiants de TOUTES les pistes liées à la playlist (y compris les pistes manquantes, masquées à l'affichage),
     * dans l'ordre enregistré.
     */
    @Query("SELECT song_id FROM playlist_songs WHERE playlist_id = :playlistId ORDER BY position ASC, song_id ASC")
    suspend fun getOrderedSongIds(playlistId: Long): List<Long>

    /**
     * Enregistre le nouvel ordre choisi par glisser-déposer dans l'écran de la playlist.
     *
     * [visibleOrder] = les pistes AFFICHÉES (donc hors pistes manquantes) dans leur nouvel ordre. On ne passe pas par
     * [reorderSong] avec un simple index : les positions enregistrées peuvent avoir des trous (pistes retirées) et les
     * pistes manquantes occupent des positions sans être affichées, l'index de la liste ne correspondrait donc pas.
     * Ici, les emplacements occupés par des pistes visibles reçoivent, dans l'ordre, les pistes visibles réordonnées ;
     * les pistes masquées gardent leur emplacement relatif. Les positions sont ensuite réécrites de 0 à n-1 (plus de trous).
     *
     * Retourne false (et n'écrit rien) si [visibleOrder] ne correspond pas aux pistes visibles de la playlist.
     */
    @Transaction
    suspend fun applyVisibleOrder(playlistId: Long, visibleOrder: List<Long>): Boolean {
        val all = getOrderedSongIds(playlistId)
        val visible = visibleOrder.toSet()
        val slots = all.filter { it in visible }
        if (visible.size != visibleOrder.size || slots.size != visibleOrder.size) return false
        val next = visibleOrder.iterator()
        val finalOrder = all.map { id -> if (id in visible) next.next() else id }
        finalOrder.forEachIndexed { index, songId -> setSongPosition(playlistId, songId, index) }
        touchPlaylist(playlistId)
        return true
    }

    @Query("SELECT position FROM playlist_songs WHERE playlist_id = :playlistId AND song_id = :songId LIMIT 1")
    suspend fun getSongPosition(playlistId: Long, songId: Long): Int?

    @Query("UPDATE playlist_songs SET position = position - 1 WHERE playlist_id = :playlistId AND position BETWEEN :from AND :to")
    suspend fun shiftPositionsDown(playlistId: Long, from: Int, to: Int)

    @Query("UPDATE playlist_songs SET position = position + 1 WHERE playlist_id = :playlistId AND position BETWEEN :from AND :to")
    suspend fun shiftPositionsUp(playlistId: Long, from: Int, to: Int)

    @Query("UPDATE playlist_songs SET position = :position WHERE playlist_id = :playlistId AND song_id = :songId")
    suspend fun setSongPosition(playlistId: Long, songId: Long, position: Int)

    /**
     * Duplique une playlist complète sous un nouveau nom.
     * Retourne l'ID de la nouvelle playlist.
     */
    @Transaction
    suspend fun duplicatePlaylist(sourceId: Long, newName: String): Long {
        val newPlaylistId = insertPlaylist(
            PlaylistEntity(name = newName)
        )
        val songs = getSongsForPlaylist(sourceId)
        val refs = songs.mapIndexed { index, song ->
            PlaylistSongCrossRef(
                playlistId = newPlaylistId,
                songId     = song.id,
                position   = index,
            )
        }
        insertCrossRefs(refs)
        return newPlaylistId
    }
}

// ── Projection SQL ────────────────────────────────────────────────────────

/** Résumé enrichi d'une playlist (utilisé dans l'onglet Playlists). */
data class PlaylistSummary(
    @ColumnInfo(name = "id")               val id: Long,
    @ColumnInfo(name = "name")             val name: String,
    @ColumnInfo(name = "created_at")       val createdAt: Long,
    @ColumnInfo(name = "updated_at")       val updatedAt: Long,
    @ColumnInfo(name = "song_count")       val songCount: Int,
    @ColumnInfo(name = "total_duration_ms") val totalDurationMs: Long,
    @ColumnInfo(name = "artwork_path")     val artworkPath: String?,
)