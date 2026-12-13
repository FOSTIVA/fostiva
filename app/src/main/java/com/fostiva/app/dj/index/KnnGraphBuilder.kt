package com.fostiva.app.dj.index

import com.fostiva.app.data.repository.SongFeaturesRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.data.entity.DjKnnEdgeEntity
import com.fostiva.app.dj.data.entity.DjSongFeaturesEntity
import com.fostiva.app.dj.data.repository.DjFeaturesRepository
import com.fostiva.app.dj.data.repository.DjGraphRepository
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.dj.analysis.MusicalCompatibility
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/**
 * Fostiva — DJ IA : construit le graphe de voisins précalculé (voir PLAN_DJ_AI_Fostiva.md §4).
 *
 * Pour chaque morceau : candidats = morceaux de son cluster + des
 * [DjModelConstants.CLUSTER_NEIGHBORS_QUERIED] clusters centroïdes les plus proches
 * (jamais toute la bibliothèque) → score multi-composantes → top-N sauvegardé comme
 * arêtes "directes" (passe 1) + un échantillon déterministe de voisins-de-voisins
 * comme arêtes "passe 2" (exploration uniquement, voir DjRankingEngine).
 *
 * Utilise MusicalCompatibility (copié depuis l'ancien SimilarityCalculator, voir sa
 * publiques keySimilarity/bpmSimilarity) pour rester cohérent avec Smart Shuffle sur
 * la logique Camelot/BPM, plutôt que de dupliquer cette logique.
 *
 * CORRECTIF (voir log-20261029_224213, 22:46:51 — « NOT NULL constraint failed: dj_knn_edge.score ») :
 * un score NaN était calculé pour l'une des paires du 6e morceau traité. SQLite enregistre NaN comme NULL, la
 * colonne `score` est NOT NULL : l'exception remontait hors de la boucle et ANNULAIT TOUTE la reconstruction
 * (l'index restait à ~810 morceaux, le DJ IA jamais « prêt » → repli aléatoire). Comme la paire fautive est
 * déterministe, CHAQUE reconstruction échouait au même endroit. Désormais :
 *   1. les vecteurs / centroïdes invalides (NaN, Inf, dimension différente) sont écartés AVANT le calcul, avec log ;
 *   2. le cosinus est accumulé en Double (plus de dépassement Float → Inf/Inf = NaN) ;
 *   3. toute arête dont le score (ou une composante) n'est pas fini est ABANDONNÉE (jamais écrite, jamais remplacée
 *      par un faux score) et DÉTAILLÉE dans le log : songIds, valeur de chaque composante et entrées brutes
 *      (bpm, confiance, tonalités) — c'est ce log qui désignera la vraie source du NaN en amont ;
 *   4. un morceau qui échoue est isolé (log + suite) au lieu d'interrompre les ~2700 autres.
 */
@Singleton
class KnnGraphBuilder @Inject constructor(
    private val songRepository: SongRepository,
    private val songFeaturesRepository: SongFeaturesRepository,
    private val djFeaturesRepository: DjFeaturesRepository,
    private val graphRepository: DjGraphRepository,
    private val logger: DjLogger,
) {
    private val gson = Gson()

    private companion object {
        /** Nombre maximal de détails « score non fini » écrits par reconstruction (le compteur total reste exact). */
        const val MAX_NON_FINITE_DETAILS = 25
        /** Nombre maximal de morceaux invalides listés individuellement. */
        const val MAX_INVALID_LISTED = 15
    }

    /** Décomposition d'un score d'arête — sert au calcul ET au diagnostic des valeurs non finies. */
    private class EdgeComponents(
        val audio: Float, val key: Float, val bpm: Float, val mood: Float,
        val artistBonus: Float, val genreVeto: Float,
    ) {
        val total: Float get() = (0.35f * audio) + (0.15f * key) + (0.15f * bpm) + (0.15f * mood) + artistBonus + genreVeto
        fun allFinite(): Boolean = total.isFinite() && audio.isFinite() && key.isFinite() && bpm.isFinite() &&
                mood.isFinite() && artistBonus.isFinite() && genreVeto.isFinite()
        fun describe(): String =
            "audio=$audio clé=$key bpm=$bpm mood=$mood artiste=$artistBonus veto=$genreVeto total=$total"
    }

    suspend fun rebuildAll(): Int = withContext(Dispatchers.Default) {
        val buildStart = System.currentTimeMillis()
        val clusters = graphRepository.getAllClusters()
        if (clusters.isEmpty()) {
            logger.log(DjLogger.Category.INDEX, "Aucun cluster — lancer ClusterBuilder avant KnnGraphBuilder")
            return@withContext 0
        }

        // ── Centroïdes : parse + validation (finis, même dimension) ──
        val rawCentroids = clusters.associate { it.clusterId to parseVector(it.centroidJson) }
        val centroidDim = rawCentroids.values.filterNotNull().groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key
        val centroids = HashMap<Int, FloatArray>()
        for ((id, c) in rawCentroids) {
            if (c == null || c.size != centroidDim || !allFinite(c)) {
                logger.log(DjLogger.Category.INDEX, "Centroïde du cluster $id INVALIDE (absent, non fini ou dimension ≠ $centroidDim) — cluster ignoré")
            } else centroids[id] = c
        }

        val allFeatures = djFeaturesRepository.getAll().filter { it.effnetEmbeddingJson != null && it.clusterId != null }
        logger.log(
            DjLogger.Category.INDEX,
            "rebuildAll() — ${allFeatures.size} morceaux avec embeddings+cluster, ${centroids.size}/${clusters.size} centroïdes valides (dim=$centroidDim), préchargement métadonnées…",
        )

        // Pré-charge métadonnées légères (artiste, genre) pour tous les morceaux concernés.
        val metaStart = System.currentTimeMillis()
        val songMeta = allFeatures.associate { f ->
            f.songId to runCatching { songRepository.findById(f.songId) }.getOrNull()
        }
        val legacyFeatures = allFeatures.associate { f ->
            f.songId to runCatching { songFeaturesRepository.getFeatures(f.songId) }.getOrNull()
        }
        logger.log(DjLogger.Category.INDEX, "Préchargement métadonnées ok en ${System.currentTimeMillis() - metaStart}ms")

        // ── Vecteurs EffNet : parse UNE fois + validation (voir note de classe, point 1) ──
        val parsed = allFeatures.associate { it.songId to parseVector(it.effnetEmbeddingJson) }
        val vectorDim = parsed.values.filterNotNull().groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key
        val vectors = HashMap<Long, FloatArray>(parsed.size)
        val invalidIds = ArrayList<Long>()
        for (f in allFeatures) {
            val v = parsed[f.songId]
            if (v == null || v.size != vectorDim || !allFinite(v)) invalidIds.add(f.songId) else vectors[f.songId] = v
        }
        if (invalidIds.isNotEmpty()) {
            logger.log(
                DjLogger.Category.INDEX,
                "⚠ ${invalidIds.size} morceau(x) écarté(s) de l'index : embedding illisible, non fini (NaN/Inf) ou de dimension ≠ $vectorDim. " +
                        "songIds (${minOf(invalidIds.size, MAX_INVALID_LISTED)} premiers) : ${invalidIds.take(MAX_INVALID_LISTED)}",
            )
        }
        val usable = allFeatures.filter { f -> f.songId in vectors && f.clusterId != null && centroids.containsKey(f.clusterId!!) }
        val orphanClusterCount = allFeatures.count { f -> f.songId in vectors && (f.clusterId == null || !centroids.containsKey(f.clusterId!!)) }
        if (orphanClusterCount > 0) {
            logger.log(DjLogger.Category.INDEX, "⚠ $orphanClusterCount morceau(x) pointent vers un cluster absent/invalide — écartés de cette reconstruction")
        }

        // CORRECTIF CRASH (OOM) conservé : le JSON mood de chaque morceau n'est parsé qu'UNE fois pour toute la reconstruction.
        val moodMaps = usable.associate {
            it.songId to com.fostiva.app.dj.analysis.MoodThemeTags.parse(it.moodThemeJson)
        }
        // AUDIT des entrées (diagnostic) : une ligne qui dit, AVANT le calcul des scores, quelles données de base sont
        // anormales (non finies, hors plage, absentes). Désigne la source d'un NaN même si aucune arête ne tombe dessus.
        auditInputs(usable, legacyFeatures, moodMaps)
        // CORRECTIF CRASH #2 conservé : lookup O(1) au lieu d'un parcours linéaire de `allFeatures`.
        val featuresBySongId = usable.associateBy { it.songId }
        val byCluster = usable.groupBy { it.clusterId!! }

        // Clusters voisins : identiques pour tous les morceaux d'un même cluster → calculés UNE fois par cluster
        // (avant : retri des centroïdes pour chaque morceau). Résultat strictement identique (tri stable).
        val nearestByCluster: Map<Int, List<Int>> = centroids.keys.associateWith { cid ->
            val own = centroids.getValue(cid)
            centroids.entries
                .sortedBy { squaredDistance(own, it.value) }
                .take(DjModelConstants.CLUSTER_NEIGHBORS_QUERIED + 1) // +1 car le cluster courant y est aussi
                .map { it.key }
        }

        var processed = 0
        var failedSongs = 0
        var nonFiniteEdges = 0
        var songsWithoutEdges = 0
        var totalEdges = 0L
        val rebuildStart = System.currentTimeMillis()
        logger.log(DjLogger.Category.INDEX, "Début boucle KNN — ${usable.size} morceaux, ${centroids.size} clusters")

        for (feature in usable) {
            ensureActive() // reconstruction annulable : le worker arrêté par le système ne doit pas finir des minutes de calcul
            try {
                val vecA = vectors.getValue(feature.songId)
                val candidatePool = nearestByCluster[feature.clusterId!!].orEmpty()
                    .flatMap { byCluster[it].orEmpty() }
                    .filter { it.songId != feature.songId }

                val scored = ArrayList<Pair<Long, Float>>(candidatePool.size)
                for (candidate in candidatePool) {
                    val vecB = vectors[candidate.songId] ?: continue
                    val comp = computeEdgeComponents(feature, candidate, vecA, vecB, songMeta, legacyFeatures, moodMaps)
                    if (!comp.allFinite()) {
                        nonFiniteEdges++
                        if (nonFiniteEdges <= MAX_NON_FINITE_DETAILS) {
                            logNonFinite(feature, candidate, comp, legacyFeatures, songMeta)
                        }
                        continue // arête abandonnée : jamais écrite, jamais remplacée par un faux score
                    }
                    scored.add(candidate.songId to comp.total)
                }
                scored.sortByDescending { it.second }

                val direct = scored.take(DjModelConstants.KNN_DIRECT_NEIGHBORS).mapIndexed { rank, (id, score) ->
                    DjKnnEdgeEntity(songId = feature.songId, neighborSongId = id, score = score, rank = rank, isDirect = true)
                }

                // Passe 2 déterministe : voisins-des-voisins du meilleur candidat direct, hors doublons.
                val secondPass = if (direct.isNotEmpty()) {
                    val bestNeighborId = direct.first().neighborSongId
                    val bestNeighborCluster = featuresBySongId[bestNeighborId]?.clusterId
                    val directIds = direct.mapTo(HashSet()) { it.neighborSongId }
                    byCluster[bestNeighborCluster].orEmpty()
                        .filter { it.songId != feature.songId && it.songId !in directIds }
                        .mapNotNull { c ->
                            val vecC = vectors[c.songId] ?: return@mapNotNull null
                            val sim = cosineSimilarity(vecA, vecC)
                            if (!sim.isFinite()) { nonFiniteEdges++; return@mapNotNull null }
                            c.songId to sim
                        }
                        .sortedByDescending { it.second }
                        .take(DjModelConstants.KNN_SECOND_PASS_NEIGHBORS)
                        .mapIndexed { rank, (id, score) ->
                            DjKnnEdgeEntity(songId = feature.songId, neighborSongId = id, score = score, rank = rank, isDirect = false)
                        }
                } else emptyList()

                val edges = direct + secondPass
                if (edges.isEmpty()) {
                    songsWithoutEdges++
                    logger.log(DjLogger.Category.INDEX, "songId=${feature.songId} : aucune arête valide (candidats=${candidatePool.size}) — non indexé")
                }
                graphRepository.replaceEdgesForSong(feature.songId, edges)
                totalEdges += edges.size
                processed++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Un morceau fautif ne doit JAMAIS annuler l'index des autres (voir note de classe, point 4).
                failedSongs++
                logger.log(
                    DjLogger.Category.INDEX,
                    "ÉCHEC indexation songId=${feature.songId} — ${e::class.simpleName}: ${e.message} (morceau ignoré, reconstruction poursuivie)",
                )
            }
            // Progression périodique : un crash pendant rebuildAll() laisse ainsi une trace exacte.
            val done = processed + failedSongs
            if (done % 100 == 0 && done > 0) {
                logger.log(
                    DjLogger.Category.INDEX,
                    "rebuildAll() progression : $done/${usable.size} en ${System.currentTimeMillis() - rebuildStart}ms",
                )
            }
        }

        logger.log(
            DjLogger.Category.INDEX,
            "Graphe KNN reconstruit : $processed/${usable.size} morceaux indexés, $failedSongs échec(s), $songsWithoutEdges sans arête, " +
                    "${invalidIds.size} écarté(s) (embedding invalide), $nonFiniteEdges arête(s) abandonnée(s) (score non fini), " +
                    "$totalEdges arêtes écrites — total ${System.currentTimeMillis() - buildStart}ms",
        )
        if (nonFiniteEdges > MAX_NON_FINITE_DETAILS) {
            logger.log(DjLogger.Category.INDEX, "(${nonFiniteEdges - MAX_NON_FINITE_DETAILS} détail(s) de score non fini non listé(s) — seuls les $MAX_NON_FINITE_DETAILS premiers sont détaillés)")
        }
        processed
    }

    private fun computeEdgeComponents(
        a: DjSongFeaturesEntity,
        b: DjSongFeaturesEntity,
        vecA: FloatArray,
        vecB: FloatArray,
        songMeta: Map<Long, com.fostiva.app.data.model.Song?>,
        legacyFeatures: Map<Long, com.fostiva.app.data.model.SongFeatures?>,
        moodMaps: Map<Long, Map<String, Float>>,
    ): EdgeComponents {
        val audioSim = cosineSimilarity(vecA, vecB)

        val songA = songMeta[a.songId]
        val songB = songMeta[b.songId]
        val artistBonus = if (songA?.artist != null && songA.artist == songB?.artist) 0.15f else 0f

        val featA = legacyFeatures[a.songId]
        val featB = legacyFeatures[b.songId]
        val keySim = MusicalCompatibility.keySimilarity(featA?.musicalKey, featA?.mode, featB?.musicalKey, featB?.mode)
        val bpmSim = MusicalCompatibility.bpmSimilarity(
            featA?.bpm ?: 0f, featB?.bpm ?: 0f,
            featA?.tempoConfidence ?: 0.5f, featB?.tempoConfidence ?: 0.5f,
        )

        // Mood déjà parsé une seule fois dans `moodMaps` — ici on ne fait plus QUE la comparaison.
        val moodSim = com.fostiva.app.dj.analysis.MoodThemeTags.similarity(
            moodMaps[a.songId] ?: emptyMap(), moodMaps[b.songId] ?: emptyMap(),
        )

        // Véto catégoriel : styles Discogs très différents (ex. "Children's" vs "Pop")
        // pénalisent fortement même si l'audio brut semble proche.
        val genreVeto = if (a.discogsTopStyle != null && b.discogsTopStyle != null && a.discogsTopStyle != b.discogsTopStyle) {
            -0.25f
        } else 0f

        return EdgeComponents(audioSim, keySim, bpmSim, moodSim, artistBonus, genreVeto)
    }

    /**
     * Audit des données d'entrée du graphe. Compte (et liste les premiers songIds) pour chaque anomalie :
     * bpm / confiance de tempo (song_features), grille / structure / danceability (dj_song_features) non finis ou hors
     * plage, valeurs de tags mood non finies, morceaux sans ligne song_features. Aucune donnée n'est modifiée.
     */
    private fun auditInputs(
        usable: List<DjSongFeaturesEntity>,
        legacy: Map<Long, com.fostiva.app.data.model.SongFeatures?>,
        moodMaps: Map<Long, Map<String, Float>>,
    ) {
        val issues = LinkedHashMap<String, MutableList<Long>>()
        fun flag(kind: String, id: Long) { issues.getOrPut(kind) { ArrayList() }.add(id) }
        for (f in usable) {
            val l = legacy[f.songId]
            if (l == null) flag("sans song_features", f.songId)
            else {
                if (!l.bpm.isFinite()) flag("bpm non fini (song_features)", f.songId)
                else if (l.bpm <= 0f) flag("bpm ≤ 0 (song_features)", f.songId)
                if (!l.tempoConfidence.isFinite()) flag("confiance tempo non finie", f.songId)
                else if (l.tempoConfidence < 0f || l.tempoConfidence > 1f) flag("confiance tempo hors [0,1]", f.songId)
            }
            if (!f.bpm.isFinite()) flag("bpm non fini (dj_song_features)", f.songId)
            if (!f.beatGridConfidence.isFinite()) flag("confiance grille non finie", f.songId)
            if (!f.structureConfidence.isFinite()) flag("confiance structure non finie", f.songId)
            if (f.danceability != null && !f.danceability.isFinite()) flag("danceability non finie", f.songId)
            if (moodMaps[f.songId].orEmpty().values.any { !it.isFinite() }) flag("tag mood non fini", f.songId)
        }
        if (issues.isEmpty()) {
            logger.log(DjLogger.Category.INDEX, "Audit des entrées du graphe : aucune anomalie sur ${usable.size} morceaux (bpm, confiances, danceability, mood)")
        } else {
            logger.log(
                DjLogger.Category.INDEX,
                "⚠ Audit des entrées du graphe (${usable.size} morceaux) : " +
                        issues.entries.joinToString(" ; ") { "${it.key}=${it.value.size} (ex. songIds ${it.value.take(5)})" },
            )
        }
    }

    /** Fiche de diagnostic d'une arête abandonnée : tout ce qu'il faut pour remonter à la source du NaN. */
    private fun logNonFinite(
        a: DjSongFeaturesEntity,
        b: DjSongFeaturesEntity,
        comp: EdgeComponents,
        legacy: Map<Long, com.fostiva.app.data.model.SongFeatures?>,
        meta: Map<Long, com.fostiva.app.data.model.Song?>,
    ) {
        val la = legacy[a.songId]
        val lb = legacy[b.songId]
        logger.log(
            DjLogger.Category.INDEX,
            "⚠ SCORE NON FINI — arête ${a.songId}→${b.songId} abandonnée | ${comp.describe()} | " +
                    "A '${meta[a.songId]?.title}': bpm=${la?.bpm} conf=${la?.tempoConfidence} clé=${la?.musicalKey}/${la?.mode} style=${a.discogsTopStyle} | " +
                    "B '${meta[b.songId]?.title}': bpm=${lb?.bpm} conf=${lb?.tempoConfidence} clé=${lb?.musicalKey}/${lb?.mode} style=${b.discogsTopStyle}",
        )
    }

    private fun parseVector(json: String?): FloatArray? =
        if (json.isNullOrBlank()) null else runCatching { gson.fromJson(json, FloatArray::class.java) }.getOrNull()

    private fun allFinite(v: FloatArray): Boolean {
        for (x in v) if (!x.isFinite()) return false
        return true
    }

    /** Cosinus accumulé en Double : pas de dépassement Float (a·a > 3,4e38 → Inf, puis Inf/Inf = NaN). */
    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0; var normA = 0.0; var normB = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble(); val y = b[i].toDouble()
            dot += x * y; normA += x * x; normB += y * y
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom < 1e-6) 0f else (dot / denom).coerceIn(-1.0, 1.0).toFloat()
    }

    private fun squaredDistance(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) { val d = a[i] - b[i]; sum += d * d }
        return sum
    }
}