package com.fostiva.app.dj.index

import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.data.entity.DjClusterEntity
import com.fostiva.app.dj.data.repository.DjFeaturesRepository
import com.fostiva.app.dj.data.repository.DjGraphRepository
import com.fostiva.app.dj.util.DjLogger
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Random
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Fostiva — DJ IA : clustering DÉTERMINISTE (k-means++, seed fixe) sur les embeddings
 * EffNet, pour permettre le passage à l'échelle (voir PLAN_DJ_AI_Fostiva.md §4).
 *
 * k = ceil(N / TARGET_CLUSTER_SIZE) — volontairement généreux (petits clusters
 * précis plutôt que peu de gros clusters flous). Aucun aléatoire non maîtrisé :
 * la seed est fixe (DjModelConstants.KMEANS_SEED), donc un rebuild sur les mêmes
 * données produit toujours le même résultat.
 *
 * CORRECTIF (voir log-20261029_224213 — index bloqué à ~810 morceaux) :
 *   1. un embedding illisible, non fini (NaN/Inf) ou de dimension différente est désormais ÉCARTÉ du clustering avec un
 *      log (songIds). Avant : un seul vecteur NaN contaminait son centroïde puis tous les calculs en aval ;
 *   2. la norme L2 est calculée en Double (pas de dépassement Float) ;
 *   3. un centroïde non fini n'est jamais persisté (on conserve le précédent) et c'est loggé ;
 *   4. la boucle s'arrête réellement à la convergence : l'ancien `return@repeat` ne faisait que passer à l'itération
 *      suivante (les 25 itérations tournaient toujours, pour un résultat identique) ;
 *   5. fiche de résultat dans le log : itérations réellement effectuées, morceaux écartés, tailles min/max des clusters.
 */
@Singleton
class ClusterBuilder @Inject constructor(
    private val featuresRepository: DjFeaturesRepository,
    private val graphRepository: DjGraphRepository,
    private val logger: DjLogger,
) {
    private val gson = Gson()

    private companion object {
        const val MAX_INVALID_LISTED = 15
    }

    suspend fun rebuild(): Int = withContext(Dispatchers.Default) {
        val start = System.currentTimeMillis()
        val withEmbedding = featuresRepository.getAll().filter { it.effnetEmbeddingJson != null }
        if (withEmbedding.size < 20) {
            logger.log(DjLogger.Category.INDEX, "Trop peu de morceaux analysés (${withEmbedding.size}) pour clusteriser — ignoré")
            return@withContext 0
        }

        // ── Parse + validation des embeddings ──
        val parsed = withEmbedding.map { f ->
            f.songId to runCatching { gson.fromJson(f.effnetEmbeddingJson, FloatArray::class.java) }.getOrNull()
        }
        val dim = parsed.mapNotNull { it.second }.groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key ?: 0
        val invalidIds = ArrayList<Long>()
        val vectors = ArrayList<Pair<Long, FloatArray>>(parsed.size)
        for ((songId, v) in parsed) {
            if (v == null || v.size != dim || dim == 0 || !allFinite(v)) invalidIds.add(songId)
            else vectors.add(songId to l2Normalize(v))
        }
        if (invalidIds.isNotEmpty()) {
            logger.log(
                DjLogger.Category.INDEX,
                "⚠ Clustering : ${invalidIds.size} embedding(s) écarté(s) (illisible, non fini NaN/Inf ou dimension ≠ $dim). " +
                        "songIds (${minOf(invalidIds.size, MAX_INVALID_LISTED)} premiers) : ${invalidIds.take(MAX_INVALID_LISTED)}",
            )
        }
        if (vectors.size < 20) {
            logger.log(DjLogger.Category.INDEX, "Trop peu d'embeddings valides (${vectors.size}) pour clusteriser — ignoré")
            return@withContext 0
        }

        val k = ceil(vectors.size.toDouble() / DjModelConstants.TARGET_CLUSTER_SIZE).toInt().coerceIn(1, vectors.size)

        val random = Random(DjModelConstants.KMEANS_SEED)
        var centroids = kmeansPlusPlusInit(vectors.map { it.second }, k, random)
        val assignments = IntArray(vectors.size)
        var iterationsDone = 0
        var nonFiniteCentroids = 0

        for (iteration in 0 until DjModelConstants.KMEANS_MAX_ITERATIONS) {
            ensureActive()
            iterationsDone = iteration + 1
            var changed = false
            for (i in vectors.indices) {
                val v = vectors[i].second
                var bestCluster = 0
                var bestDist = Float.MAX_VALUE
                for (c in centroids.indices) {
                    val d = squaredDistance(v, centroids[c])
                    if (d < bestDist) { bestDist = d; bestCluster = c }
                }
                if (assignments[i] != bestCluster) { assignments[i] = bestCluster; changed = true }
            }

            val sums = Array(k) { FloatArray(dim) }
            val counts = IntArray(k)
            for (i in vectors.indices) {
                val c = assignments[i]
                counts[c]++
                val v = vectors[i].second
                for (d in 0 until dim) sums[c][d] += v[d]
            }
            val previous = centroids
            centroids = Array(k) { c ->
                if (counts[c] == 0) previous[c]
                else {
                    val fresh = FloatArray(dim) { d -> sums[c][d] / counts[c] }
                    if (allFinite(fresh)) fresh else { nonFiniteCentroids++; previous[c] }
                }
            }
            if (!changed && iteration > 0) break
        }

        // Persiste les assignations et les centroïdes.
        for (i in vectors.indices) {
            if (i % 200 == 0) ensureActive()
            featuresRepository.updateClusterId(vectors[i].first, assignments[i])
        }
        val counts = IntArray(k)
        for (a in assignments) counts[a]++
        val clusterEntities = (0 until k).map { c ->
            DjClusterEntity(clusterId = c, centroidJson = gson.toJson(centroids[c]), songCount = counts[c])
        }
        graphRepository.replaceClusters(clusterEntities)

        logger.log(
            DjLogger.Category.INDEX,
            "Clustering reconstruit : $k clusters pour ${vectors.size} morceaux (dim=$dim, ${iterationsDone} itération(s), " +
                    "taille min=${counts.min()} max=${counts.max()}, ${invalidIds.size} écarté(s), $nonFiniteCentroids centroïde(s) non fini(s) évité(s)) en ${System.currentTimeMillis() - start}ms",
        )
        k
    }

    private fun kmeansPlusPlusInit(vectors: List<FloatArray>, k: Int, random: Random): Array<FloatArray> {
        val chosen = mutableListOf(vectors[random.nextInt(vectors.size)])
        while (chosen.size < k) {
            val distances = vectors.map { v -> chosen.minOf { squaredDistance(v, it) } }
            val total = distances.sum().coerceAtLeast(1e-6f)
            var threshold = random.nextFloat() * total
            var pickIndex = 0
            for (i in distances.indices) {
                threshold -= distances[i]
                if (threshold <= 0f) { pickIndex = i; break }
            }
            chosen.add(vectors[pickIndex])
        }
        return chosen.toTypedArray()
    }

    private fun allFinite(v: FloatArray): Boolean {
        for (x in v) if (!x.isFinite()) return false
        return true
    }

    private fun squaredDistance(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) { val d = a[i] - b[i]; sum += d * d }
        return sum
    }

    /** Norme L2 accumulée en Double (voir note de classe, point 2). */
    private fun l2Normalize(v: FloatArray): FloatArray {
        var norm = 0.0
        for (x in v) norm += x.toDouble() * x.toDouble()
        val n = sqrt(norm).coerceAtLeast(1e-6)
        return FloatArray(v.size) { (v[it] / n).toFloat() }
    }
}