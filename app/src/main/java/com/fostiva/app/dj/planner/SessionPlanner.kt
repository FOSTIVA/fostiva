package com.fostiva.app.dj.planner

import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.data.repository.DjFeaturesRepository
import com.fostiva.app.dj.ranking.DjRankingEngine
import com.fostiva.app.dj.ranking.RankedCandidate
import com.fostiva.app.dj.session.DjLookaheadConfig
import com.fostiva.app.dj.session.SessionProfileBuilder
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.dj.worldmodel.WorldModelState
import com.fostiva.app.dj.worldmodel.WorldModelUpdater
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : "Session Planner" v2 — recherche en faisceau SUR LA FENÊTRE ROULANTE (RÉÉCRIT).
 *
 * v2 : le planificateur ne part plus d'UN morceau courant mais de la FENÊTRE de séance
 * (≤ [DjLookaheadConfig.WINDOW_SIZE] morceaux, jouées + déjà prédites). À chaque pas simulé le
 * candidat testé est AJOUTÉ à la fenêtre (qui glisse : on perd le plus ancien) et le profil moyen
 * est recalculé — exactement la logique qui sera appliquée au vrai tampon de prédictions.
 *
 * Profondeur : [DjLookaheadConfig.PLANNER_DEPTH] (2 par défaut) × largeur
 * [DjModelConstants.SESSION_PLANNER_BEAM_WIDTH]. Contrairement à avant (profondeur 3, ~15-20 s),
 * on peut rester peu profond : le tampon de 5 prédictions enchaînées fait déjà du multi-pas, et le
 * scoring est maintenant batché/en mémoire (voir DjRankingEngine).
 */
@Singleton
class SessionPlanner @Inject constructor(
    private val rankingEngine: DjRankingEngine,
    private val profileBuilder: SessionProfileBuilder,
    private val featuresRepository: DjFeaturesRepository,
    private val worldModelUpdater: WorldModelUpdater,
    private val logger: DjLogger,
) {
    /**
     * Retourne le meilleur prochain morceau pour la fenêtre [timelineIds] (chronologique, jouées puis
     * prédites). [worldModel] doit être l'état PROJETÉ (jouées + prédites déjà faites).
     */
    suspend fun planNext(
        timelineIds: List<Long>,
        worldModel: WorldModelState,
        excludeSongIds: Set<Long>,
        songsById: Map<Long, Song>,
        depth: Int = DjLookaheadConfig.PLANNER_DEPTH,
    ): RankedCandidate? {
        val start = System.currentTimeMillis()
        val window = timelineIds.takeLast(DjLookaheadConfig.WINDOW_SIZE)
        // v4 : contexte de la séance entière (plus important que les derniers morceaux seuls — voir DjLookaheadConfig).
        val context = timelineIds.takeLast(DjLookaheadConfig.SESSION_CONTEXT_SIZE)
        logger.log(
            DjLogger.Category.PLANNER,
            "planNext — fenêtre de ${window.size}/${DjLookaheadConfig.WINDOW_SIZE} morceaux $window + contexte de séance de " +
                    "${context.size}/${DjLookaheadConfig.SESSION_CONTEXT_SIZE} morceaux (poids ${"%.0f".format(DjLookaheadConfig.SESSION_CONTEXT_WEIGHT * 100)} % " +
                    "${if (context.size > window.size) "actif" else "inactif : séance courte"}) " +
                    "(depth=$depth, beamWidth=${DjModelConstants.SESSION_PLANNER_BEAM_WIDTH})",
        )
        val branches = search(window, context, worldModel, excludeSongIds, songsById, depth, isRoot = true)
        val best = branches.maxByOrNull { it.second }
        val elapsed = System.currentTimeMillis() - start
        if (best != null) {
            logger.log(
                DjLogger.Category.PLANNER,
                "planNext → choisi=${best.first.songId} '${songsById[best.first.songId]?.title}' " +
                        "scoreTrajectoire=${"%.3f".format(best.second)} branches=${branches.size} en ${elapsed}ms",
            )
        } else {
            logger.log(DjLogger.Category.PLANNER, "planNext — aucune branche valide (fenêtre=$window) en ${elapsed}ms")
        }
        return best?.first
    }

    private suspend fun search(
        window: List<Long>,
        context: List<Long>,
        worldModel: WorldModelState,
        excludeSongIds: Set<Long>,
        songsById: Map<Long, Song>,
        depthRemaining: Int,
        isRoot: Boolean,
    ): List<Pair<RankedCandidate, Float>> {
        val profile = profileBuilder.build(window, context)
        val candidates = rankingEngine.rankForSession(
            windowIds = window, profile = profile, worldModel = worldModel,
            excludeSongIds = excludeSongIds, songsById = songsById, silent = !isRoot,
        ).take(DjModelConstants.SESSION_PLANNER_BEAM_WIDTH)
        if (candidates.isEmpty()) return emptyList()
        if (depthRemaining <= 1) return candidates.map { it to it.finalScore }

        return candidates.map { candidate ->
            val simulated = simulateStateAfter(worldModel, candidate, songsById)
            val nextWindow = (window + candidate.songId).takeLast(DjLookaheadConfig.WINDOW_SIZE)
            val nextContext = (context + candidate.songId).takeLast(DjLookaheadConfig.SESSION_CONTEXT_SIZE)
            val sub = search(nextWindow, nextContext, simulated, excludeSongIds + candidate.songId, songsById, depthRemaining - 1, isRoot = false)
            val bestSub = sub.maxOfOrNull { it.second } ?: 0f
            candidate to (candidate.finalScore + 0.6f * bestSub) // le futur compte, mais moins que le pas immédiat
        }
    }

    private suspend fun simulateStateAfter(state: WorldModelState, candidate: RankedCandidate, songsById: Map<Long, Song>): WorldModelState {
        val song = songsById[candidate.songId]
        return worldModelUpdater.update(
            state = state, playedSongId = candidate.songId,
            artist = song?.artist, album = song?.album, genre = song?.genre,
            features = featuresRepository.getBySongId(candidate.songId),
            silent = true,
        )
    }
}