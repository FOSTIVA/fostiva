package com.fostiva.app.dj.stats.catalog

import com.fostiva.app.dj.stats.model.ConfidenceLevel
import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Page Statistiques : score = wow + confidence + freshness + novelty +
 * completeness (voir §12 de la relecture externe — délibérément SIMPLE et
 * additif tant qu'il n'y a pas de données comportementales réelles sur
 * l'usage du dashboard ; l'objectif reste "quelle carte est la plus
 * intéressante pour cette personne maintenant", pas "quelle carte maximise le
 * swipe"). [personal_significance] du §13/14 n'est volontairement PAS inclus
 * dans cette V1 — il nécessite une baseline par utilisateur (entropie de sa
 * distribution artiste/genre) qui n'apporte de valeur qu'une fois le reste du
 * système observé en usage réel.
 */
@Singleton
class StatCardScorer @Inject constructor(
    private val seenCardsStore: SeenCardsStore,
    private val logger: DjLogger,
) {
    companion object {
        private const val NOVELTY_FULL: Float = 1f
        private const val NOVELTY_DECAYED: Float = 0.3f
        private const val NOVELTY_DECAY_WINDOW_MS: Long = 7 * 86_400_000L
    }

    private fun confidenceScore(level: ConfidenceLevel): Float = when (level) {
        ConfidenceLevel.EMERGENT -> 0.2f
        ConfidenceLevel.PRELIMINAIRE -> 0.4f
        ConfidenceLevel.FIABLE -> 0.7f
        ConfidenceLevel.SOLIDE -> 0.85f
        ConfidenceLevel.ANNUEL -> 1f
    }

    private fun noveltyScore(cardId: String): Float {
        val lastShown = seenCardsStore.lastShownAt(cardId)
        if (lastShown == 0L) return NOVELTY_FULL
        val elapsed = System.currentTimeMillis() - lastShown
        return if (elapsed >= NOVELTY_DECAY_WINDOW_MS) NOVELTY_FULL else NOVELTY_DECAYED
    }

    fun score(content: StatCardContent, confidenceLevel: ConfidenceLevel): Float {
        val def = StatCardCatalog.definitionFor(content.id) ?: return 0f
        val wow = def.wow.toFloat() / 5f
        val confidence = confidenceScore(confidenceLevel)
        val freshness = def.freshnessHint
        val novelty = noveltyScore(content.id)
        val completeness = 1f // les cartes non éligibles sont déjà exclues en amont

        val total = wow + confidence + freshness + novelty + completeness
        logger.log(
            DjLogger.Category.STATS,
            "score(${content.id}) = wow=$wow confiance=$confidence fraicheur=$freshness " +
                    "nouveaute=$novelty completude=$completeness -> $total",
        )
        return total
    }

    fun markShown(cardId: String) = seenCardsStore.markShown(cardId)
}