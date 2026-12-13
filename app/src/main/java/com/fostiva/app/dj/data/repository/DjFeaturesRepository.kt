package com.fostiva.app.dj.data.repository

import com.fostiva.app.dj.data.dao.DjAnalyzedRow
import com.fostiva.app.dj.data.dao.DjSongFeaturesDao
import com.fostiva.app.dj.data.entity.DjSongFeaturesEntity
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : accès à dj_song_features. Logging détaillé (catégorie DATABASE)
 * sur les écritures et les lectures "de masse" (getAll, count) — PAS sur les lectures
 * unitaires très fréquentes (getBySongId, appelée potentiellement des centaines de
 * fois par décision de ranking) afin de ne pas dégrader les performances avec un
 * flush disque à chaque appel ; ces lectures restent visibles indirectement via les
 * logs agrégés de DjRankingEngine (catégorie RANKING).
 */
@Singleton
class DjFeaturesRepository @Inject constructor(
    private val dao: DjSongFeaturesDao,
    private val logger: DjLogger,
) {
    suspend fun upsert(entity: DjSongFeaturesEntity) = withContext(Dispatchers.IO) {
        dao.upsert(entity)
        logger.logDb(
            "UPSERT", "dj_song_features",
            "songId=${entity.songId} bpm=${entity.bpm} beatPhase=${entity.beatPhaseMs}ms " +
                    "beatGridConf=${entity.beatGridConfidence} structureConf=${entity.structureConfidence} " +
                    "discogsTopStyle=${entity.discogsTopStyle} danceability=${entity.danceability} " +
                    "hasEffnet=${entity.effnetEmbeddingJson != null} hasMusicnn=${entity.musicnnTagsJson != null} " +
                    "hasMoodTheme=${entity.moodThemeJson != null} hasInstrument=${entity.instrumentJson != null}",
        )
    }

    suspend fun getBySongId(songId: Long): DjSongFeaturesEntity? =
        withContext(Dispatchers.IO) { dao.getBySongId(songId) }

    suspend fun getBySongIds(songIds: List<Long>): List<DjSongFeaturesEntity> = withContext(Dispatchers.IO) {
        val result = dao.getBySongIds(songIds)
        logger.logDb("SELECT (batch)", "dj_song_features", "demandés=${songIds.size} trouvés=${result.size}")
        result
    }

    suspend fun getAll(): List<DjSongFeaturesEntity> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val result = dao.getAll()
        logger.logDb("SELECT *", "dj_song_features", "lignes=${result.size}", System.currentTimeMillis() - start)
        result
    }

    suspend fun getAnalyzedSongIds(): Set<Long> = withContext(Dispatchers.IO) {
        val ids = dao.getAnalyzedSongIds().toSet()
        logger.logDb("SELECT song_id", "dj_song_features", "morceaux déjà analysés=${ids.size}")
        ids
    }

    /** Lignes réduites (song_id, embedding exploitable ?) — voir DjSongFeaturesDao.getAnalyzedRows et DjReadiness.countsOf. */
    suspend fun getAnalyzedRows(): List<DjAnalyzedRow> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val rows = dao.getAnalyzedRows()
        logger.logDb(
            "SELECT song_id,usable", "dj_song_features",
            "lignes=${rows.size} (avec embedding exploitable=${rows.count { it.usable }})", System.currentTimeMillis() - start,
        )
        rows
    }

    /** Supprime les lignes orphelines (morceaux disparus de la bibliothèque). Par paquets : limite SQLite de variables par requête. */
    suspend fun deleteBySongIds(songIds: Collection<Long>): Int = withContext(Dispatchers.IO) {
        var deleted = 0
        songIds.chunked(DELETE_CHUNK).forEach { deleted += dao.deleteBySongIds(it) }
        logger.logDb("DELETE (orphelins)", "dj_song_features", "demandés=${songIds.size} supprimés=$deleted")
        deleted
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) {
        val c = dao.count()
        logger.logDb("COUNT", "dj_song_features", "total=$c")
        c
    }

    suspend fun updateClusterId(songId: Long, clusterId: Int) = withContext(Dispatchers.IO) {
        dao.updateClusterId(songId, clusterId)
    }

    suspend fun getByCluster(clusterId: Int): List<DjSongFeaturesEntity> = withContext(Dispatchers.IO) {
        val result = dao.getByCluster(clusterId)
        logger.logDb("SELECT WHERE cluster_id", "dj_song_features", "cluster=$clusterId membres=${result.size}")
        result
    }

    /** Voir DjSongFeaturesDao.getSongIdsWithMissingBeatGrid — passe de réparation bpm/grille. */
    suspend fun getSongIdsWithMissingBeatGrid(): List<Long> = withContext(Dispatchers.IO) {
        val ids = dao.getSongIdsWithMissingBeatGrid()
        logger.logDb("SELECT WHERE bpm<=0 OR beatGridConf<=0", "dj_song_features", "candidats réparation=${ids.size}")
        ids
    }

    suspend fun updateBeatGrid(songId: Long, bpm: Float, beatPhaseMs: Float, beatGridConfidence: Float) =
        withContext(Dispatchers.IO) {
            dao.updateBeatGrid(songId, bpm, beatPhaseMs, beatGridConfidence)
            logger.logDb(
                "UPDATE (réparation grille)", "dj_song_features",
                "songId=$songId bpm=$bpm beatPhase=${beatPhaseMs}ms beatGridConf=$beatGridConfidence",
            )
        }

    private companion object {
        /** Taille maximale d'un paquet pour `IN (:ids)` (SQLite plafonne les variables d'une requête). */
        const val DELETE_CHUNK = 500
    }
}