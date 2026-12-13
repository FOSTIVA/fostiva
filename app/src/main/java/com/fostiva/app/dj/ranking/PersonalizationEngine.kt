package com.fostiva.app.dj.ranking

import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.data.entity.DjPersonalizationEntity
import com.fostiva.app.dj.data.repository.DjPersonalizationRepository
import com.fostiva.app.dj.util.DjLogger
import com.google.gson.Gson
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : personnalisation en ligne, BORNÉE (voir PLAN_DJ_AI_Fostiva.md §5).
 *
 * Maintient un delta additif par feature nommée (voir FeatureVectorBuilder.Keys),
 * appliqué SUR les poids de base — jamais à leur place. Trois garde-fous contre
 * l'instabilité :
 *   1. Régularisation L2 vers zéro à chaque mise à jour (sans signal fort et répété,
 *      les deltas retombent naturellement vers 0).
 *   2. Pas d'apprentissage petit et amorti (un seul événement ne peut pas faire un
 *      grand saut).
 *   3. Contribution finale plafonnée à ±[DjModelConstants.PERSONALIZATION_MAX_RELATIVE_ADJUSTMENT]
 *      du score de base, appliquée par [DjRankingEngine] — jamais ici directement.
 */
@Singleton
class PersonalizationEngine @Inject constructor(
    private val repository: DjPersonalizationRepository,
    private val logger: DjLogger,
) {
    private val gson = Gson()
    private val mutex = Mutex()
    private var cachedDeltas: MutableMap<String, Float>? = null

    private suspend fun loadDeltas(): MutableMap<String, Float> {
        cachedDeltas?.let { return it }
        val entity = repository.getPersonalization()
        val map = if (entity != null) {
            gson.fromJson(entity.weightsJson, Map::class.java).entries
                .associate { it.key.toString() to (it.value as Number).toFloat() }
                .toMutableMap()
        } else {
            mutableMapOf()
        }
        cachedDeltas = map
        return map
    }

    /** Delta actuel [-1, 1] pour une feature — 0 si jamais ajusté (comportement identique au modèle générique). */
    suspend fun getDelta(featureKey: String): Float = mutex.withLock { loadDeltas()[featureKey] ?: 0f }

    suspend fun getAllDeltas(): Map<String, Float> = mutex.withLock { loadDeltas().toMap() }

    /**
     * Met à jour les deltas après un événement (skip précoce = signal négatif, écoute
     * complète/favori = signal positif) pour un candidat dont on connaît le vecteur de
     * features. Descente de gradient stochastique très simple + régularisation L2.
     */
    suspend fun recordFeedback(features: Map<String, Float>, positive: Boolean) = mutex.withLock {
        val deltas = loadDeltas()
        val label = if (positive) 1f else 0f
        val lr = DjModelConstants.PERSONALIZATION_LEARNING_RATE
        val l2 = DjModelConstants.PERSONALIZATION_L2_REGULARIZATION

        for ((key, value) in features) {
            val current = deltas[key] ?: 0f
            // Gradient simplifié : pousse le delta dans le sens du signal, proportionnellement
            // à la valeur de la feature pour ce candidat, avec régularisation vers 0.
            val gradient = (label - 0.5f) * value
            val updated = (current + lr * gradient - lr * l2 * current).coerceIn(-1f, 1f)
            deltas[key] = updated
        }

        val entity = DjPersonalizationEntity(
            weightsJson = gson.toJson(deltas),
            updateCount = (repository.getPersonalization()?.updateCount ?: 0) + 1,
        )
        repository.savePersonalization(entity)
        logger.log(DjLogger.Category.PERSONALIZATION, "feedback positive=$positive deltas=$deltas")
    }

    suspend fun reset() = mutex.withLock {
        repository.resetPersonalization()
        cachedDeltas = mutableMapOf()
        logger.log(DjLogger.Category.PERSONALIZATION, "Personnalisation réinitialisée")
    }
}
