package com.fostiva.app.data.model

/**
 * Fostiva — Modèle domaine : Entrée d'historique de lecture
 *
 * Représente une piste jouée, avec son horodatage et la source de lecture.
 * Convertie depuis [PlayHistoryEntity] par [PlayHistoryRepository].
 *
 * Utilisée par :
 *   - [HistoryPanel] : affichage des 30 dernières pistes.
 *   - [SmartShuffleEngine] : fenêtre de non-répétition 50% de la bibliothèque.
 */
data class PlayHistory(

    /** ID unique de l'entrée d'historique (auto-généré par Room). */
    val id: Long = 0,

    /**
     * ID de la piste jouée — FK vers [Song.id].
     * La piste peut être [Song.isMissing] = true si le fichier a été supprimé
     * depuis la lecture.
     */
    val songId: Long,

    /** Timestamp Unix (ms) du moment où la piste a commencé à jouer. */
    val playedAt: Long = System.currentTimeMillis(),

    /**
     * Source de déclenchement de la lecture.
     * Utilisée pour distinguer les lectures volontaires des lectures automatiques
     * dans les statistiques et l'algorithme Smart Shuffle.
     */
    val source: Source,
) {
    /**
     * Source de déclenchement de la lecture.
     *
     * @property MANUAL       Lecture déclenchée manuellement par l'utilisateur
     *                        (tap sur une piste, menu ⋮, QueuePanel).
     * @property SHUFFLE      Mode aléatoire classique (sans analyse audio).
     * @property SMART_SHUFFLE Mode Smart Shuffle — séquençage par similarité audio.
     */
    enum class Source {
        MANUAL,
        SHUFFLE,
        SMART_SHUFFLE,
    }
}
