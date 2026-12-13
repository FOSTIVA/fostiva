package com.fostiva.app.data.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.fostiva.app.data.entity.SongEntity
import kotlinx.coroutines.flow.Flow

/**
 * Fostiva — DAO : Table `songs`
 *
 * BUG #6 FIX — Ajout de [getAllSongs] :
 *   Requête batch retournant toutes les chansons en une seule opération.
 *   Utilisée par [SongRepository.getAllSongsAsMap] pour le diff de scan O(1),
 *   en remplacement de l'ancienne boucle N × [findByFilePath] (O(n²)).
 */
@Dao
interface SongDao {

    // ── Lecture (Flow) ────────────────────────────────────────────────

    @Query("SELECT * FROM songs WHERE is_missing = 0 ORDER BY title COLLATE NOCASE ASC")
    fun observeAllSongs(): Flow<List<SongEntity>>

    @Query("""
        SELECT * FROM songs
        WHERE is_missing = 0
        ORDER BY artist COLLATE NOCASE ASC,
                 album  COLLATE NOCASE ASC,
                 disc_number ASC,
                 track_number ASC
    """)
    fun observeAllSongsByArtist(): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE is_missing = 0 ORDER BY added_at DESC")
    fun observeAllSongsByDateAdded(): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE is_favorite = 1 AND is_missing = 0 ORDER BY title COLLATE NOCASE ASC")
    fun observeFavorites(): Flow<List<SongEntity>>

    /** Version suspend pour FavoritesPlaylistManager. */
    @Query("SELECT * FROM songs WHERE is_favorite = 1 AND is_missing = 0 ORDER BY title COLLATE NOCASE ASC")
    suspend fun getFavoriteSongs(): List<SongEntity>

    @Query("""
        SELECT * FROM songs
        WHERE (artist = :artist OR album_artist = :artist)
          AND is_missing = 0
        ORDER BY album COLLATE NOCASE ASC, disc_number ASC, track_number ASC
    """)
    fun observeSongsByArtist(artist: String): Flow<List<SongEntity>>

    @Query("""
        SELECT * FROM songs
        WHERE album = :album AND is_missing = 0
        ORDER BY disc_number ASC, track_number ASC
    """)
    fun observeSongsByAlbum(album: String): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE genre = :genre AND is_missing = 0 ORDER BY title COLLATE NOCASE ASC")
    fun observeSongsByGenre(genre: String): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE file_path LIKE :folderPrefix || '%' AND is_missing = 0 ORDER BY title COLLATE NOCASE ASC")
    fun observeSongsInFolder(folderPrefix: String): Flow<List<SongEntity>>

    /**
     * FIX RECHERCHE FLOUE : plus utilisée par [SongRepository.searchSongs]
     * (voir SongRepository.kt — remplacée par un scoring FuzzyMatcher en
     * mémoire sur observeAllSongs()). Conservée uniquement pour compatibilité
     * ascendante ; ne fait toujours qu'une correspondance exacte de sous-chaîne.
     */
    @Deprecated("Remplacée par la recherche floue dans SongRepository.searchSongs — voir FuzzyMatcher")
    @Query("""
        SELECT * FROM songs
        WHERE is_missing = 0
          AND (title  LIKE '%' || :query || '%'
            OR artist LIKE '%' || :query || '%'
            OR album  LIKE '%' || :query || '%')
        ORDER BY title COLLATE NOCASE ASC
        LIMIT 200
    """)
    fun searchSongs(query: String): Flow<List<SongEntity>>

    @Query("SELECT COUNT(*) FROM songs WHERE is_missing = 0")
    fun observeSongCount(): Flow<Int>

    @Query("""
        SELECT
            COALESCE(NULLIF(album_artist,''), artist) AS artist,
            COUNT(DISTINCT album)                     AS album_count,
            COUNT(*)                                  AS song_count
        FROM songs
        WHERE is_missing = 0
        GROUP BY artist
        ORDER BY artist COLLATE NOCASE ASC
    """)
    fun observeArtistSummaries(): Flow<List<ArtistSummary>>

    @Query("""
        SELECT
            album,
            COALESCE(NULLIF(album_artist,''), artist) AS artist,
            year,
            artwork_path,
            COUNT(*) AS song_count,
            SUM(duration_ms) AS total_duration_ms
        FROM songs
        WHERE is_missing = 0
        GROUP BY album
        ORDER BY album COLLATE NOCASE ASC
    """)
    fun observeAlbumSummaries(): Flow<List<AlbumSummary>>

    @Query("""
        SELECT genre, COUNT(*) AS song_count
        FROM songs
        WHERE is_missing = 0 AND genre != ''
        GROUP BY genre
        ORDER BY song_count DESC
    """)
    fun observeGenreSummaries(): Flow<List<GenreSummary>>

    // ── Lectures ponctuelles (suspend) ────────────────────────────────

    @Query("SELECT * FROM songs WHERE file_path = :filePath LIMIT 1")
    suspend fun findByFilePath(filePath: String): SongEntity?

    @Query("SELECT * FROM songs WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): SongEntity?

    @Query("SELECT file_path FROM songs")
    suspend fun getAllFilePaths(): List<String>

    /**
     * BUG #6 FIX — Charge toutes les chansons en une requête.
     *
     * Utilisé par [SongRepository.getAllSongsAsMap] pour construire
     * un Map<filePath, Song> en O(n), évitant N appels [findByFilePath].
     *
     * Note : inclut les pistes manquantes (is_missing = 1) car le diff
     * doit savoir si elles existent en DB pour les re-marquer présentes.
     */
    @Query("SELECT * FROM songs")
    suspend fun getAllSongs(): List<SongEntity>

    @Query("SELECT * FROM songs WHERE is_smart_shuffle_analyzed = 0 AND is_missing = 0 LIMIT :limit")
    suspend fun getUnanalyzedSongs(limit: Int = 50): List<SongEntity>

    // CORRECTIF (vitesse — voir discussion du 26/08) : ordre de priorité PARTAGÉ entre les
    // DEUX workers d'analyse (celui-ci pour ShuffleAnalysisWorker, getAllSongsByPriority
    // ci-dessous pour DjDeepAnalysisWorker) :
    //   1. Morceaux déjà écoutés au moins une fois — le plus récemment joué en premier
    //      (forte chance d'être réécoutés bientôt : rend le DJ IA utile plus vite là où ça
    //      compte réellement pour l'utilisateur).
    //   2. Morceaux jamais écoutés — le plus récemment ajouté à la bibliothèque en premier.
    //   3. À égalité, ID croissant (ordre stable et déterministe, essentiel pour que les
    //      deux workers convergent sur les mêmes morceaux à peu près en même temps).
    // Avant ce correctif, getUnanalyzedSongs() n'avait AUCUN ORDER BY (ordre SQLite non
    // garanti) et DjDeepAnalysisWorker itérait par artiste/album alphabétique — les deux
    // étaient donc constamment désynchronisés (voir logs : DjDeepAnalysisWorker tombait sans
    // cesse sur des morceaux que Shuffle n'avait pas encore traités, bpm=0 stocké puis
    // réparé plus tard pour rien).
    @Query(
        """
        SELECT s.* FROM songs s
        LEFT JOIN (
            SELECT song_id, MAX(played_at) AS last_played FROM play_history GROUP BY song_id
        ) ph ON s.id = ph.song_id
        WHERE s.is_smart_shuffle_analyzed = 0 AND s.is_missing = 0
        ORDER BY
            CASE WHEN ph.last_played IS NULL THEN 1 ELSE 0 END ASC,
            ph.last_played DESC,
            s.added_at DESC,
            s.id ASC
        LIMIT :limit
        """,
    )
    suspend fun getUnanalyzedSongsByPriority(limit: Int = 50): List<SongEntity>

    /** Voir getUnanalyzedSongsByPriority — même ordre, mais SANS filtre sur le flag Shuffle,
     * pour que DjDeepAnalysisWorker suive la même priorité (il track son propre "déjà
     * analysé" via dj_song_features, pas via is_smart_shuffle_analyzed). */
    @Query(
        """
        SELECT s.* FROM songs s
        LEFT JOIN (
            SELECT song_id, MAX(played_at) AS last_played FROM play_history GROUP BY song_id
        ) ph ON s.id = ph.song_id
        WHERE s.is_missing = 0
        ORDER BY
            CASE WHEN ph.last_played IS NULL THEN 1 ELSE 0 END ASC,
            ph.last_played DESC,
            s.added_at DESC,
            s.id ASC
        """,
    )
    suspend fun getAllSongsByPriority(): List<SongEntity>

    @Query("SELECT COUNT(*) FROM songs WHERE is_smart_shuffle_analyzed = 1")
    suspend fun getAnalyzedSongCount(): Int

    // ── Écriture ──────────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongs(songs: List<SongEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSong(song: SongEntity): Long

    @Update
    suspend fun updateSong(song: SongEntity)

    @Update
    suspend fun updateSongs(songs: List<SongEntity>)

    @Query("UPDATE songs SET is_favorite = :isFavorite WHERE id = :id")
    suspend fun setFavorite(id: Long, isFavorite: Boolean)

    @Query("UPDATE songs SET is_missing = :missing WHERE id = :id")
    suspend fun setMissing(id: Long, missing: Boolean)

    @Query("UPDATE songs SET is_missing = 1 WHERE file_path IN (:filePaths)")
    suspend fun markMissingByPaths(filePaths: List<String>)

    @Query("UPDATE songs SET is_smart_shuffle_analyzed = 1, bpm = :bpm WHERE id = :id")
    suspend fun markSmartShuffleAnalyzed(id: Long, bpm: Float)

    @Query("UPDATE songs SET artwork_path = :artworkPath WHERE id = :id")
    suspend fun updateArtworkPath(id: Long, artworkPath: String?)

    /**
     * AJOUT (suppression de fichiers audio) : retire définitivement des chansons de la bibliothèque.
     * Les clés étrangères en cascade nettoient seules les playlists (playlist_songs) et les analyses
     * (song_features) ; l'historique d'écoute passe en SET_DEFAULT (les statistiques passées sont conservées).
     */
    @Query("DELETE FROM songs WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>): Int

    @Query("DELETE FROM songs WHERE is_missing = 1 AND last_modified_at < :olderThanMs")
    suspend fun deleteStaleMissingSongs(olderThanMs: Long)

    @Query("SELECT COUNT(*) FROM songs")
    suspend fun getTotalSongCount(): Int

    @Query("SELECT COUNT(*) FROM songs WHERE is_smart_shuffle_analyzed = 0 AND is_missing = 0")
    suspend fun countUnanalyzedSongs(): Int

    @Query("SELECT COUNT(*) FROM songs WHERE is_missing = 1")
    suspend fun getMissingSongCount(): Int

    // CORRECTIF (session du 26/08 — logs log-20260826_104520.txt) : avant le correctif
    // précédent, ShuffleAnalysisWorker marquait `is_smart_shuffle_analyzed = 1` SANS jamais
    // écrire dans `song_features` (bug corrigé depuis). Résultat : ~420 morceaux restent
    // avec le flag à 1 mais AUCUNE ligne dans song_features — et comme
    // getUnanalyzedSongs()/countUnanalyzedSongs() filtrent sur ce flag, ces morceaux ne
    // seront JAMAIS repris par le worker corrigé, même après réinstallation de l'app tant
    // que la base de données survit (ce qui n'est pas le cas ici vu votre process de test,
    // mais utile si un jour une vraie migration est introduite). Cette requête les détecte :
    // flag=1 ET aucune ligne correspondante dans song_features. On ne touche PAS aux
    // morceaux dont l'entrée existe avec bpm<=0 (ceux-là ont été réellement traités par le
    // nouveau code et n'ont simplement pas de tempo détectable — les rejouer en boucle à
    // chaque session serait un gaspillage sans fin).
    @Query(
        "UPDATE songs SET is_smart_shuffle_analyzed = 0 " +
                "WHERE is_smart_shuffle_analyzed = 1 " +
                "AND id NOT IN (SELECT song_id FROM song_features)",
    )
    suspend fun resetShuffleFlagsMissingFeatures(): Int
}

// ── Projections SQL ───────────────────────────────────────────────────────────

data class ArtistSummary(
    @ColumnInfo(name = "artist")      val artist    : String,
    @ColumnInfo(name = "album_count") val albumCount: Int,
    @ColumnInfo(name = "song_count")  val songCount : Int,
)

data class AlbumSummary(
    @ColumnInfo(name = "album")             val album          : String,
    @ColumnInfo(name = "artist")            val artist         : String,
    @ColumnInfo(name = "year")              val year           : Int,
    @ColumnInfo(name = "artwork_path")      val artworkPath    : String?,
    @ColumnInfo(name = "song_count")        val songCount      : Int,
    @ColumnInfo(name = "total_duration_ms") val totalDurationMs: Long,
)

data class GenreSummary(
    @ColumnInfo(name = "genre")      val genre    : String,
    @ColumnInfo(name = "song_count") val songCount: Int,
)