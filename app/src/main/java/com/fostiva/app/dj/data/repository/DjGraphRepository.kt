package com.fostiva.app.dj.data.repository

import com.fostiva.app.dj.data.dao.DjClusterDao
import com.fostiva.app.dj.data.dao.DjKnnEdgeDao
import com.fostiva.app.dj.data.dao.DjTransitionOutcomeDao
import com.fostiva.app.dj.data.entity.DjClusterEntity
import com.fostiva.app.dj.data.entity.DjKnnEdgeEntity
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : regroupe l'accès aux clusters, au graphe KNN et aux statistiques
 * de transition. Logging détaillé (catégorie DATABASE) sur toutes les écritures et
 * les opérations "de masse" ; getCandidates (1 appel par décision de ranking, pas
 * une boucle serrée) est loggé avec sa durée pour surveiller le passage à l'échelle
 * sur une grosse bibliothèque.
 */
@Singleton
class DjGraphRepository @Inject constructor(
    private val clusterDao: DjClusterDao,
    private val knnEdgeDao: DjKnnEdgeDao,
    private val outcomeDao: DjTransitionOutcomeDao,
    private val logger: DjLogger,
) {
    // ── Clusters ─────────────────────────────────────────────────────
    suspend fun replaceClusters(clusters: List<DjClusterEntity>) = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        clusterDao.clearAll()
        clusterDao.upsertAll(clusters)
        logger.logDb(
            "REPLACE ALL", "dj_cluster",
            "nouveaux clusters=${clusters.size} tailles=${clusters.map { it.songCount }}",
            System.currentTimeMillis() - start,
        )
    }

    suspend fun getAllClusters(): List<DjClusterEntity> = withContext(Dispatchers.IO) {
        val result = clusterDao.getAll()
        logger.logDb("SELECT *", "dj_cluster", "clusters=${result.size}")
        result
    }

    suspend fun clusterCount(): Int = withContext(Dispatchers.IO) { clusterDao.count() }

    // ── Graphe KNN ───────────────────────────────────────────────────
    suspend fun replaceEdgesForSong(songId: Long, edges: List<DjKnnEdgeEntity>) = withContext(Dispatchers.IO) {
        knnEdgeDao.clearForSong(songId)
        knnEdgeDao.upsertAll(edges)
        val direct = edges.count { it.isDirect }
        val secondPass = edges.size - direct
        logger.logDb("REPLACE", "dj_knn_edge", "songId=$songId directes=$direct passe2=$secondPass")
    }

    suspend fun getCandidates(songId: Long, directLimit: Int, secondPassLimit: Int): List<DjKnnEdgeEntity> =
        withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            val result = knnEdgeDao.getDirectNeighbors(songId, directLimit) +
                    knnEdgeDao.getSecondPassNeighbors(songId, secondPassLimit)
            logger.logDb(
                "SELECT (candidats)", "dj_knn_edge",
                "songId=$songId directLimit=$directLimit secondPassLimit=$secondPassLimit trouvés=${result.size}",
                System.currentTimeMillis() - start,
            )
            result
        }

    suspend fun indexedSongCount(): Int = withContext(Dispatchers.IO) {
        val c = knnEdgeDao.countIndexedSongs()
        logger.logDb("COUNT DISTINCT song_id", "dj_knn_edge", "morceaux indexés=$c")
        c
    }

    // ── Statistiques de transition (bonus personnel) ────────────────
    suspend fun recordOutcome(songIdA: Long, songIdB: Long, good: Boolean) = withContext(Dispatchers.IO) {
        outcomeDao.incrementOutcome(songIdA, songIdB, good = if (good) 1 else 0, bad = if (good) 0 else 1)
        logger.logDb("UPSERT (increment)", "dj_transition_outcome", "A=$songIdA B=$songIdB good=$good")
    }

    /** Bonus [-0.1, +0.1] basé sur l'historique réel de cet enchaînement chez cet utilisateur. */
    suspend fun getOutcomeBonus(songIdA: Long, songIdB: Long): Float = withContext(Dispatchers.IO) {
        val outcome = outcomeDao.get(songIdA, songIdB) ?: return@withContext 0f
        val total = outcome.goodCount + outcome.badCount
        if (total < 2) return@withContext 0f // pas assez de données, neutre
        val ratio = outcome.goodCount.toFloat() / total.toFloat()
        ((ratio - 0.5f) * 0.2f).coerceIn(-0.1f, 0.1f)
    }
}