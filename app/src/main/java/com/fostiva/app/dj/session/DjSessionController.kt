package com.fostiva.app.dj.session

import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.data.entity.DjWorldModelStateEntity
import com.fostiva.app.dj.data.repository.DjFeaturesRepository
import com.fostiva.app.dj.data.repository.DjGraphRepository
import com.fostiva.app.dj.data.repository.DjPersonalizationRepository
import com.fostiva.app.dj.planner.SessionPlanner
import com.fostiva.app.dj.ranking.RankedCandidate
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.dj.worldmodel.WorldModelState
import com.fostiva.app.dj.worldmodel.WorldModelUpdater
import com.google.gson.Gson
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : orchestrateur central du cycle de décision v2 (RÉÉCRIT).
 *
 * v2 :
 *  - [predictNext] remplace pickNext() : la décision se base sur la FENÊTRE ROULANTE de séance
 *    (jouées + prédites) et sur un état de monde PROJETÉ (état réel + simulation des prédictions
 *    déjà faites, recalculée à la volée — jamais stockée, donc aucune dérive si le tampon est invalidé).
 *  - [commitPlayed] est appelé quand un morceau DÉMARRE réellement (quel que soit le mode, voir
 *    DjPlaybackController.onSongStarted) et non plus au moment du choix.
 *  - Le feedback (personnalisation + statistiques de transition) est conservé PAR morceau prédit
 *    (plusieurs prédictions coexistent maintenant), au lieu d'un seul "dernier choix".
 */
@Singleton
class DjSessionController @Inject constructor(
    private val sessionPlanner: SessionPlanner,
    private val worldModelUpdater: WorldModelUpdater,
    private val personalizationRepository: DjPersonalizationRepository,
    private val featuresRepository: DjFeaturesRepository,
    private val graphRepository: DjGraphRepository,
    private val songRepository: SongRepository,
    private val personalizationEngine: com.fostiva.app.dj.ranking.PersonalizationEngine,
    private val logger: DjLogger,
) {
    private val gson = Gson()
    private val mutex = Mutex()

    private var state: WorldModelState = WorldModelState()
    private var restored = false

    /** Vecteur de features ayant servi à choisir chaque morceau prédit — pour attribuer le feedback. */
    private val featureVectorBySongId = LinkedHashMap<Long, Map<String, Float>>()
    /** songId prédit → morceau qui le précédait dans la fenêtre — pour DjGraphRepository.recordOutcome. */
    private val predecessorBySongId = LinkedHashMap<Long, Long>()

    private fun trimMemo() {
        while (featureVectorBySongId.size > 40) featureVectorBySongId.remove(featureVectorBySongId.keys.first())
        while (predecessorBySongId.size > 40) predecessorBySongId.remove(predecessorBySongId.keys.first())
    }

    suspend fun restoreOrStart() = mutex.withLock { restoreLocked() }

    private suspend fun restoreLocked() {
        if (restored) return
        val saved = personalizationRepository.getWorldModelState()
        state = if (saved != null) {
            try { gson.fromJson(saved.stateJson, WorldModelState::class.java) } catch (e: Exception) { WorldModelState() }
        } else WorldModelState()
        restored = true
        logger.log(DjLogger.Category.SESSION, "Session restaurée/démarrée — songsPlayedInSession=${state.songsPlayedInSession}")
    }

    suspend fun currentState(): WorldModelState = mutex.withLock { state }

    /**
     * Prédit le morceau qui suit la fenêtre [timelineIds] (jouées puis déjà prédites [plannedAheadIds],
     * qui sont aussi la fin de [timelineIds]). Ne modifie PAS l'état réel.
     */
    suspend fun predictNext(
        timelineIds: List<Long>,
        plannedAheadIds: List<Long>,
        excludeSongIds: Set<Long>,
    ): RankedCandidate? = mutex.withLock {
        restoreLocked()
        val songsById = songRepository.getAllSongsByIdMap()

        // État projeté = état réel + simulation (silencieuse) des morceaux déjà prédits.
        var projected = state
        for (id in plannedAheadIds) {
            val s = songsById[id]
            projected = worldModelUpdater.update(
                state = projected, playedSongId = id, artist = s?.artist, album = s?.album, genre = s?.genre,
                features = featuresRepository.getBySongId(id), silent = true,
            )
        }
        logger.log(
            DjLogger.Category.WORLDMODEL,
            "état projeté pour la prédiction : réel(songsPlayed=${state.songsPlayedInSession}) + ${plannedAheadIds.size} prédit(s) " +
                    "→ fatigue artistes=${projected.artistFatigue.entries.sortedByDescending { it.value }.take(3).joinToString { "${it.key}:${"%.2f".format(it.value)}" }}",
        )

        val chosen = sessionPlanner.planNext(timelineIds, projected, excludeSongIds, songsById) ?: return@withLock null
        featureVectorBySongId[chosen.songId] = chosen.featureVector
        timelineIds.lastOrNull()?.let { predecessorBySongId[chosen.songId] = it }
        trimMemo()
        chosen
    }

    /** À appeler quand [songId] a réellement DÉMARRÉ (commit de l'état réel). */
    suspend fun commitPlayed(songId: Long) = mutex.withLock {
        restoreLocked()
        val song = songRepository.findById(songId)
        val features = featuresRepository.getBySongId(songId)
        state = worldModelUpdater.update(
            state = state, playedSongId = songId,
            artist = song?.artist, album = song?.album, genre = song?.genre, features = features,
        )
        persistStateLocked()
    }

    /** Feedback réel (skip précoce = négatif, écoute complète/favori = positif) sur un morceau prédit par le DJ IA. */
    suspend fun notifyOutcome(songId: Long, positive: Boolean) {
        val (featureVector, predecessor) = mutex.withLock { featureVectorBySongId[songId] to predecessorBySongId[songId] }
        if (featureVector != null) personalizationEngine.recordFeedback(featureVector, positive)
        if (predecessor != null) graphRepository.recordOutcome(predecessor, songId, positive)
    }

    suspend fun resetSession() = mutex.withLock {
        state = WorldModelState()
        restored = true
        featureVectorBySongId.clear()
        predecessorBySongId.clear()
        persistStateLocked()
        logger.log(DjLogger.Category.SESSION, "Session réinitialisée (état du monde remis à zéro : fatigue, énergie, valence)")
    }

    private suspend fun persistStateLocked() {
        personalizationRepository.saveWorldModelState(
            DjWorldModelStateEntity(stateJson = gson.toJson(state), sessionStartedAt = state.sessionStartedAt),
        )
    }
}