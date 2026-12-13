package com.fostiva.app.dj.ranking

import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.data.repository.DjGraphRepository
import com.fostiva.app.dj.session.DjLookaheadConfig
import com.fostiva.app.dj.session.SessionProfile
import com.fostiva.app.dj.session.SessionProfileBuilder
import com.fostiva.app.dj.session.SessionProfiles
import com.fostiva.app.dj.session.UserSequenceStore
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.dj.worldmodel.WorldModelState
import javax.inject.Inject
import javax.inject.Singleton

data class RankedCandidate(
    val songId: Long,
    val finalScore: Float,
    val featureVector: Map<String, Float>,
    val isDirect: Boolean,
    /** Décomposition lisible du score (pour les logs RANKING). */
    val breakdown: String = "",
)

/**
 * Fostiva — DJ IA : formule de ranking DÉTERMINISTE v2 — PAR PROFIL DE SÉANCE (RÉÉCRIT).
 *
 * ════════════════════════════════════════════════════════════════════
 * v2 (voir discussion — "prédire par rapport à la séance et la tendance, pas à la chanson")
 * ════════════════════════════════════════════════════════════════════
 * Avant : les candidats étaient les voisins KNN d'UN morceau (le courant) et leur score de
 * base était le score de cette arête. Maintenant :
 *  1. CANDIDATS = union des voisins KNN des morceaux de la fenêtre roulante (≤ 7, jouées ET
 *     prédites) — l'index précalculé sert toujours à ne JAMAIS scanner toute la bibliothèque.
 *  2. SCORE DE BASE = affinité du candidat avec le PROFIL MOYEN de la fenêtre (embedding moyen,
 *     tags mood moyens, danceability, bpm, styles — voir [SessionProfiles.raw] et [SessionProfiles.normalizePool]).
 *  3. COHÉRENCE DE TRAJECTOIRE = écart avec l'énergie/valence MOYENNES de la fenêtre (et plus
 *     la moyenne exponentielle de toute la séance).
 *  4. Le reste est INCHANGÉ : fatigues artiste/album/genre (état projeté), bonus de transition
 *     appris, personnalisation BORNÉE, véto de fatigue artiste > 0.92.
 *
 * ════════════════════════════════════════════════════════════════════
 * v2.1 (analyse du log du 08/10 — "les choix sont parfois très mauvais")
 * ════════════════════════════════════════════════════════════════════
 * CONSTAT : les 3 meilleurs candidats d'une passe étaient à 0.001-0.003 l'un de l'autre (embedding 0.96-0.98, mood
 * 0.94-0.99, danceability 1.00 pour TOUS, trajectoire 1.00 pour TOUS, fatigues ≈ 1) → le classement était du bruit,
 * dominé par des morceaux "hubs". CORRECTIFS :
 *  - cosinus d'embedding CENTRÉ sur le pool (supprime l'effet de hub), puis chaque composante est normalisée sur
 *    le pool (z-score → tanh) : les écarts réels deviennent visibles ;
 *  - une composante sans variance sur le pool est déclarée MORTE (ex. danceability saturée) et son poids redistribué —
 *    loggué à chaque passe ("santé des critères") ;
 *  - poids du style "top" réduit (peu fiable, s'auto-renforçait via la fenêtre) ;
 *  - BOOST des enchaînements choisis par l'utilisateur ([UserSequenceStore]) : additif, borné à +0.10, appliqué après
 *    la personnalisation — il fait pencher la balance entre candidats proches, jamais plus ; les successeurs appris du
 *    dernier morceau sont ajoutés au pool même s'ils ne sont pas voisins KNN.
 *
 * Perf : tout est batché (une requête pour les features de ~250 candidats, une seule table
 * des morceaux pour toute la passe) et le bonus de transition (1 requête par candidat) n'est
 * calculé que pour les [OUTCOME_TOP_K] meilleurs — l'ancienne version faisait 3 requêtes par
 * arête × 130 arêtes × 13 appels (≈ 33 s observées).
 */
@Singleton
class DjRankingEngine @Inject constructor(
    private val graphRepository: DjGraphRepository,
    private val featureVectorBuilder: FeatureVectorBuilder,
    private val profileBuilder: SessionProfileBuilder,
    private val personalizationEngine: PersonalizationEngine,
    private val sequenceStore: UserSequenceStore,
    private val logger: DjLogger,
) {
    companion object {
        private const val PER_SOURCE_DIRECT = 40
        private const val PER_SOURCE_SECOND_PASS = 10
        private const val MAX_CANDIDATES = 350 // 10 sources × ≤50 voisins : on garde une marge plus large qu'avec 7
        private const val OUTCOME_TOP_K = 40
    }

    private class Agg(var sources: Int = 0, var weightedSources: Float = 0f, var bestEdge: Float = -1f, var direct: Boolean = false, var fromUserSequence: Boolean = false)

    /**
     * Classe les candidats pour succéder à la fenêtre [windowIds] (ordre chronologique) selon [profile].
     * [excludeSongIds] : jamais proposés. [songsById] : table des morceaux (une seule lecture par passe).
     */
    suspend fun rankForSession(
        windowIds: List<Long>,
        profile: SessionProfile,
        worldModel: WorldModelState,
        excludeSongIds: Set<Long>,
        songsById: Map<Long, Song>,
        silent: Boolean = false,
    ): List<RankedCandidate> {
        val start = System.currentTimeMillis()
        sequenceStore.ensureLoaded() // enchaînements choisis par l'utilisateur (Room), chargés une fois
        val windowSet = windowIds.toSet()

        // 1) Candidats : voisins KNN de chaque morceau distinct de la fenêtre (les plus récents d'abord)
        val pool = LinkedHashMap<Long, Agg>()
        var edgesRaw = 0
        for ((age, src) in windowIds.asReversed().distinct().withIndex()) {
            // Poids de récence : un voisin d'un morceau récent compte plus qu'un voisin d'un morceau ancien
            // (sinon, avec 10 sources, le plafond de candidats favoriserait les morceaux "proches de tout" = hubs).
            val recencyWeight = Math.pow(DjLookaheadConfig.RECENCY_DECAY.toDouble(), age.toDouble()).toFloat()
            val edges = graphRepository.getCandidates(src, PER_SOURCE_DIRECT, PER_SOURCE_SECOND_PASS)
            edgesRaw += edges.size
            for (e in edges) {
                val id = e.neighborSongId
                if (id in excludeSongIds || id in windowSet) continue
                val a = pool.getOrPut(id) { Agg() }
                a.sources++
                a.weightedSources += recencyWeight
                if (e.score > a.bestEdge) a.bestEdge = e.score
                if (e.isDirect) a.direct = true
            }
        }
        // Successeurs appris des enchaînements choisis par l'utilisateur (A = dernier morceau de la fenêtre)
        val lastWindowId = windowIds.lastOrNull()
        var injected = 0
        if (lastWindowId != null) {
            for (b in sequenceStore.successors(lastWindowId)) {
                if (b in excludeSongIds || b in windowSet) continue
                val a = pool.getOrPut(b) { Agg() }
                if (!a.fromUserSequence) { a.fromUserSequence = true; injected++ }
            }
        }
        if (pool.isEmpty()) {
            if (!silent) logger.log(
                DjLogger.Category.RANKING,
                "  rankForSession(fenêtre=$windowIds) — AUCUN candidat : $edgesRaw arêtes brutes, tous exclus ou morceaux de la fenêtre pas encore indexés",
            )
            return emptyList()
        }
        val ids = pool.entries
            .sortedWith(
                compareByDescending<Map.Entry<Long, Agg>> { it.value.fromUserSequence } // les enchaînements appris ne sont jamais coupés par le plafond
                    .thenByDescending { it.value.weightedSources }.thenByDescending { it.value.bestEdge },
            )
            .map { it.key }
            .filter { songsById[it]?.isMissing == false }
            .take(MAX_CANDIDATES)

        // 2) Features décodées en lot (cache) + personnalisation
        val feats = profileBuilder.parsedFor(ids)
        val deltas = personalizationEngine.getAllDeltas()
        val weights = featureVectorBuilder.defaultWeights
        val wm = worldModel.copy(
            energy = profile.energy,
            valence = profile.valence,
            danceability = profile.meanDanceability ?: worldModel.danceability,
        )

        // 2b) Normalisation de l'affinité sur le pool (centrage des embeddings + z-score + détection des critères morts)
        val center = SessionProfiles.poolCenter(feats.values)
        val rawById = ids.associateWith { SessionProfiles.raw(profile, feats[it], center) }
        val norm = SessionProfiles.normalizePool(rawById.values.toList())

        // 3) Scoring phase 1 (sans bonus de transition : neutre)
        var nonFiniteDropped = 0
        fun score(id: Long, outcomeBonus: Float): RankedCandidate? {
            val song = songsById[id] ?: return null
            if ((worldModel.artistFatigue[song.artist] ?: 0f) > 0.92f) return null // véto dur (inchangé)
            val f = feats[id]
            val aff = norm.score(rawById[id] ?: SessionProfiles.raw(profile, f, center))
            val vec = featureVectorBuilder.buildForSession(
                sessionAffinity = aff.total,
                candidateEnergy = f?.energy ?: 0.5f,
                candidateValence = f?.valence ?: 0.5f,
                candidateArtist = song.artist,
                candidateAlbum = song.album,
                candidateGenre = song.genre,
                worldModel = wm,
                outcomeBonus = outcomeBonus,
            )
            var base = 0f
            for ((k, v) in vec) base += (weights[k] ?: 0f) * v
            var persoRaw = 0f
            for ((k, v) in vec) persoRaw += (deltas[k] ?: 0f) * v
            val maxAdj = base.coerceAtLeast(0.1f) * DjModelConstants.PERSONALIZATION_MAX_RELATIVE_ADJUSTMENT
            val perso = persoRaw.coerceIn(-maxAdj, maxAdj)
            // Boost (borné) des enchaînements choisis par l'utilisateur : après la personnalisation, jamais absolu.
            val seq = if (lastWindowId != null) sequenceStore.boost(lastWindowId, id) else 0f
            val final = (base + perso + seq).coerceIn(0f, 2f)
            // GARDE NaN (voir log-20261029_224213) : Float.coerceIn laisse passer NaN, et le tri décroissant place un NaN EN
            // TÊTE — un candidat au score non fini serait alors choisi en priorité. On l'écarte et on détaille pourquoi.
            if (!final.isFinite()) {
                nonFiniteDropped++
                if (!silent && nonFiniteDropped <= 5) {
                    logger.log(
                        DjLogger.Category.RANKING,
                        "  ⚠ candidat ${id} '${song.title}' ÉCARTÉ : score non fini (base=$base perso=$perso séquence=$seq " +
                                "affinité=${aff.total} énergie=${f?.energy} valence=${f?.valence} outcome=$outcomeBonus) | vecteur non fini : " +
                                vec.filterValues { !it.isFinite() }.keys,
                    )
                }
                return null
            }
            return RankedCandidate(
                songId = id, finalScore = final, featureVector = vec, isDirect = pool[id]?.direct ?: true,
                breakdown = "${aff.describe()} traj=${"%.2f".format(vec[FeatureVectorBuilder.Keys.TRAJECTORY_COHERENCE] ?: 0f)} " +
                        "src=${pool[id]?.sources} perso=${"%+.3f".format(perso)} outcome=${"%+.2f".format(outcomeBonus)}" +
                        (if (seq > 0f) " ★séquence-utilisateur=${"%+.3f".format(seq)}" else ""),
            )
        }

        val phase1 = ids.mapNotNull { score(it, 0f) }.sortedByDescending { it.finalScore }

        // 4) Phase 2 : bonus de transition réel pour les meilleurs seulement
        val lastId = windowIds.lastOrNull()
        val results = if (lastId != null) {
            val top = phase1.take(OUTCOME_TOP_K).mapNotNull { c ->
                score(c.songId, graphRepository.getOutcomeBonus(lastId, c.songId))
            }
            (top + phase1.drop(OUTCOME_TOP_K)).sortedByDescending { it.finalScore }
        } else phase1

        if (!silent) {
            logger.log(
                DjLogger.Category.RANKING,
                "  rankForSession : ${profile.describe()} | $edgesRaw arêtes brutes → ${pool.size} candidats distincts → " +
                        "${ids.size} retenus (${injected} injecté(s) via enchaînements utilisateur) → ${results.size} scorés (exclus=${excludeSongIds.size}) en ${System.currentTimeMillis() - start}ms",
            )
            logger.log(
                DjLogger.Category.RANKING,
                "  santé des critères sur le pool : ${norm.describe()}" +
                        (norm.deadComponents().takeIf { it.isNotEmpty() }?.let { " ⚠ critères MORTS (sans variance, poids redistribué) : $it" } ?: ""),
            )
            if (nonFiniteDropped > 0) {
                logger.log(DjLogger.Category.RANKING, "  ⚠ $nonFiniteDropped évaluation(s) de candidat écartée(s) (score non fini) sur cette passe")
            }
            if (results.size >= 2) {
                logger.log(
                    DjLogger.Category.RANKING,
                    "  écart #1→#2 = ${"%.3f".format(results[0].finalScore - results[1].finalScore)}, #1→#10 = " +
                            "${"%.3f".format(results[0].finalScore - results[minOf(9, results.size - 1)].finalScore)} " +
                            "(un écart #1→#10 < 0.02 signifierait que le classement reste du bruit)",
                )
            }
            results.take(3).forEachIndexed { i, c ->
                val s = songsById[c.songId]
                logger.log(
                    DjLogger.Category.RANKING,
                    "    #${i + 1} ${c.songId} '${s?.title}' — ${s?.artist} score=${"%.3f".format(c.finalScore)} | ${c.breakdown}",
                )
            }
        }
        return results
    }
}