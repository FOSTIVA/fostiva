package com.fostiva.app.data.repository

import com.fostiva.app.data.dao.ArtistSummary
import com.fostiva.app.data.dao.AlbumSummary
import com.fostiva.app.data.dao.GenreSummary
import com.fostiva.app.data.dao.SongDao
import com.fostiva.app.data.entity.toDomain
import com.fostiva.app.data.entity.toDomainList
import com.fostiva.app.data.entity.toEntity
import com.fostiva.app.data.entity.toEntityList
import com.fostiva.app.data.model.Song
import com.fostiva.app.util.FuzzyMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Repository : Pistes audio
 *
 * BUG #6 FIX — Ajout de [getAllSongsAsMap] :
 *   Méthode utilisée par [ScanDiffEngine] pour charger toutes les chansons
 *   en une seule requête SQL indexée par filePath.
 *   Remplace l'ancienne combinaison getAllFilePaths() + N × findByFilePath()
 *   qui produisait N requêtes SQL (O(n²)).
 *
 * FIX RECHERCHE FLOUE — [searchSongs] :
 *   Avant : `SongDao.searchSongs` faisait un `LIKE '%query%'` SQL — correspondance
 *   exacte de sous-chaîne uniquement. "jai" ne matchait jamais "j'ai" (apostrophe),
 *   aucune tolérance aux fautes de frappe, tri alphabétique (pas par pertinence).
 *
 *   Maintenant : on part de [SongDao.observeAllSongs] (déjà en cache Room, peu coûteux
 *   pour une bibliothèque locale de quelques milliers de titres) et on score chaque
 *   piste avec [FuzzyMatcher] sur titre/artiste/album, normalisé (sans accents,
 *   sans ponctuation). Résultat trié par pertinence décroissante, plafonné à
 *   [SEARCH_RESULT_LIMIT]. La requête SQL `searchSongs` du DAO n'est plus utilisée
 *   (conservée pour compatibilité mais dépréciée — voir SongDao.kt).
 */
@Singleton
class SongRepository @Inject constructor(
    private val songDao: SongDao,
) {
    companion object {
        private const val SEARCH_RESULT_LIMIT = 200

        /**
         * CORRECTIF PERFORMANCE (voir discussion — bibliothèques énormes, 45000+
         * morceaux) : [getAllSongsAsMap]/[getAllSongsByIdMap] rechargeaient et
         * re-mappaient la table ENTIÈRE à chaque appel — coûteux à grande échelle,
         * et appelées plusieurs fois par chargement de l'écran Statistiques. Cache
         * mémoire à durée de vie courte : assez pour couvrir une "rafale" d'appels
         * rapprochés (un seul StatsViewModel.load() en déclenche plusieurs), jamais
         * assez longtemps pour risquer de servir une bibliothèque obsolète après
         * un scan (en plus, explicitement invalidé à chaque écriture ci-dessous).
         */
        private const val ALL_SONGS_CACHE_TTL_MS = 5_000L
    }

    private val allSongsCacheMutex = Mutex()
    @Volatile private var cachedAllSongs: List<Song>? = null
    @Volatile private var cachedAllSongsAtMs: Long = 0L

    /** Voir ALL_SONGS_CACHE_TTL_MS — un seul point de chargement partagé par [getAllSongsAsMap] et [getAllSongsByIdMap]. */
    private suspend fun getAllSongsCached(): List<Song> {
        val now = System.currentTimeMillis()
        cachedAllSongs?.let { if (now - cachedAllSongsAtMs < ALL_SONGS_CACHE_TTL_MS) return it }
        return allSongsCacheMutex.withLock {
            val stillValid = cachedAllSongs
            if (stillValid != null && now - cachedAllSongsAtMs < ALL_SONGS_CACHE_TTL_MS) return@withLock stillValid
            val fresh = withContext(Dispatchers.IO) { songDao.getAllSongs().toDomainList() }
            cachedAllSongs = fresh
            cachedAllSongsAtMs = System.currentTimeMillis()
            fresh
        }
    }

    private fun invalidateAllSongsCache() {
        cachedAllSongs = null
    }

    // ── Observations (Flow) ───────────────────────────────────────────

    fun observeAllSongs(): Flow<List<Song>> =
        songDao.observeAllSongs().map { it.toDomainList() }

    fun observeAllSongsByArtist(): Flow<List<Song>> =
        songDao.observeAllSongsByArtist().map { it.toDomainList() }

    fun observeAllSongsByDateAdded(): Flow<List<Song>> =
        songDao.observeAllSongsByDateAdded().map { it.toDomainList() }

    fun observeFavorites(): Flow<List<Song>> =
        songDao.observeFavorites().map { it.toDomainList() }

    fun observeSongsByArtist(artist: String): Flow<List<Song>> =
        songDao.observeSongsByArtist(artist).map { it.toDomainList() }

    fun observeSongsByAlbum(album: String): Flow<List<Song>> =
        songDao.observeSongsByAlbum(album).map { it.toDomainList() }

    fun observeSongsByGenre(genre: String): Flow<List<Song>> =
        songDao.observeSongsByGenre(genre).map { it.toDomainList() }

    fun observeSongsInFolder(folderPath: String): Flow<List<Song>> =
        songDao.observeSongsInFolder(folderPath).map { it.toDomainList() }

    fun searchSongs(query: String): Flow<List<Song>> =
        songDao.observeAllSongs()
            .map { entities ->
                val q = query.trim()
                if (q.isBlank()) return@map entities.toDomainList()

                entities
                    .asSequence()
                    .map { entity -> entity to FuzzyMatcher.scoreSong(q, entity.title, entity.artist, entity.album, entity.genre) }
                    .filter { (_, score) -> score >= FuzzyMatcher.MIN_SCORE }
                    .sortedByDescending { (_, score) -> score }
                    .take(SEARCH_RESULT_LIMIT)
                    .map { (entity, _) -> entity }
                    .toList()
                    .toDomainList()
            }
            // FIX FREEZE : le scoring flou sur toute la bibliothèque est un calcul
            // CPU non négligeable — sans ça il tournait sur le thread appelant
            // (Main, via viewModelScope), d'où les micro-freezes à chaque frappe.
            .flowOn(Dispatchers.Default)

    fun observeSongCount(): Flow<Int> =
        songDao.observeSongCount()

    fun observeArtistSummaries(): Flow<List<ArtistSummary>> =
        songDao.observeArtistSummaries()

    fun observeAlbumSummaries(): Flow<List<AlbumSummary>> =
        songDao.observeAlbumSummaries()

    fun observeGenreSummaries(): Flow<List<GenreSummary>> =
        songDao.observeGenreSummaries()

    // ── Lectures ponctuelles (suspend) ────────────────────────────────

    suspend fun findById(id: Long): Song? = withContext(Dispatchers.IO) {
        songDao.findById(id)?.toDomain()
    }

    suspend fun findByFilePath(filePath: String): Song? = withContext(Dispatchers.IO) {
        songDao.findByFilePath(filePath)?.toDomain()
    }

    suspend fun getAllFilePaths(): List<String> = withContext(Dispatchers.IO) {
        songDao.getAllFilePaths()
    }

    /**
     * BUG #6 FIX — Charge toutes les chansons indexées par filePath.
     *
     * 1 seule requête SQL → Map<filePath, Song> pour diff O(1).
     * Utilisé par [ScanDiffEngine.applyDiff] en remplacement de
     * getAllFilePaths() + N × findByFilePath().
     */
    suspend fun getAllSongsAsMap(): Map<String, Song> = getAllSongsCached().associateBy { it.filePath }

    /**
     * PAGE STATISTIQUES — même principe que [getAllSongsAsMap] mais indexé par id,
     * utilisé par StatsRepository pour résoudre en masse artiste/genre/date d'ajout
     * d'un lot de songId issus de dj_event (bases séparées, pas de JOIN SQL possible
     * — voir DjEventDao.getDistinctPlayedSongIds).
     */
    suspend fun getAllSongsByIdMap(): Map<Long, Song> = getAllSongsCached().associateBy { it.id }

    suspend fun getUnanalyzedSongs(limit: Int = 50): List<Song> = withContext(Dispatchers.IO) {
        songDao.getUnanalyzedSongs(limit).toDomainList()
    }

    /** Voir SongDao.getUnanalyzedSongsByPriority — ordre "récemment joué/ajouté d'abord". */
    suspend fun getUnanalyzedSongsByPriority(limit: Int = 50): List<Song> = withContext(Dispatchers.IO) {
        songDao.getUnanalyzedSongsByPriority(limit).toDomainList()
    }

    /** Voir SongDao.getAllSongsByPriority — même ordre, utilisé par DjDeepAnalysisWorker. */
    suspend fun getAllSongsByPriority(): List<Song> = withContext(Dispatchers.IO) {
        songDao.getAllSongsByPriority().toDomainList()
    }

    suspend fun getAnalyzedSongCount(): Int = withContext(Dispatchers.IO) {
        songDao.getAnalyzedSongCount()
    }

    // ── Écritures (suspend) ───────────────────────────────────────────
    // CORRECTIF PERFORMANCE : chaque écriture invalide le cache court-terme de
    // getAllSongsCached() (voir plus haut) — sécurité en plus du TTL de 5s, pour
    // que le scan (ScanDiffEngine) et les favoris ne voient jamais une bibliothèque
    // obsolète juste après une modification.

    suspend fun insertSongs(songs: List<Song>): List<Long> = withContext(Dispatchers.IO) {
        songDao.insertSongs(songs.toEntityList()).also { invalidateAllSongsCache() }
    }

    suspend fun upsertSong(song: Song): Long = withContext(Dispatchers.IO) {
        songDao.upsertSong(song.toEntity()).also { invalidateAllSongsCache() }
    }

    suspend fun updateSong(song: Song) = withContext(Dispatchers.IO) {
        songDao.updateSong(song.toEntity())
        invalidateAllSongsCache()
    }

    suspend fun updateSongs(songs: List<Song>) = withContext(Dispatchers.IO) {
        songDao.updateSongs(songs.toEntityList())
        invalidateAllSongsCache()
    }

    suspend fun toggleFavorite(songId: Long, currentState: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val newState = !currentState
            songDao.setFavorite(songId, newState)
            invalidateAllSongsCache()
            newState
        }

    suspend fun getFavoriteSongs() = withContext(Dispatchers.IO) {
        songDao.getFavoriteSongs().toDomainList()
    }

    suspend fun setFavorite(songId: Long, isFavorite: Boolean) = withContext(Dispatchers.IO) {
        songDao.setFavorite(songId, isFavorite)
        invalidateAllSongsCache()
    }

    /**
     * AJOUT (suppression de fichiers audio) : retire des chansons de la base APRÈS la suppression réelle de leur
     * fichier (voir SongDeletionManager). Découpé par lots de 500 (limite de variables SQLite).
     * Retourne le nombre de lignes supprimées.
     */
    suspend fun deleteSongs(ids: Collection<Long>): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        var total = 0
        ids.distinct().chunked(500).forEach { total += songDao.deleteByIds(it) }
        invalidateAllSongsCache()
        total
    }

    suspend fun markMissingByPaths(filePaths: List<String>) = withContext(Dispatchers.IO) {
        songDao.markMissingByPaths(filePaths)
        invalidateAllSongsCache()
    }

    suspend fun markSmartShuffleAnalyzed(songId: Long, bpm: Float) = withContext(Dispatchers.IO) {
        songDao.markSmartShuffleAnalyzed(songId, bpm)
    }

    suspend fun updateArtworkPath(songId: Long, artworkPath: String?) = withContext(Dispatchers.IO) {
        songDao.updateArtworkPath(songId, artworkPath)
        invalidateAllSongsCache()
    }

    suspend fun deleteStaleMissingSongs(olderThanMs: Long) = withContext(Dispatchers.IO) {
        songDao.deleteStaleMissingSongs(olderThanMs)
        invalidateAllSongsCache()
    }

    suspend fun countUnanalyzedSongs(): Int = withContext(Dispatchers.IO) {
        songDao.countUnanalyzedSongs()
    }

    /** Voir SongDao.resetShuffleFlagsMissingFeatures — répare les séquelles de l'ancien bug. */
    suspend fun resetShuffleFlagsMissingFeatures(): Int = withContext(Dispatchers.IO) {
        songDao.resetShuffleFlagsMissingFeatures()
    }

    suspend fun getTotalSongCount(): Int = withContext(Dispatchers.IO) {
        songDao.getTotalSongCount()
    }
}