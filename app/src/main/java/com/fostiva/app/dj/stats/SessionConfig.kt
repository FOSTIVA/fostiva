package com.fostiva.app.dj.stats

/**
 * Fostiva — Page Statistiques : seuils de décision produit regroupés ici plutôt que
 * dispersés en dur dans le code (voir §10 de la relecture externe — "20 minutes
 * est une décision produit, pas une vérité universelle"). Ajuster ces valeurs ne
 * nécessite aucune migration : elles ne changent pas le schéma, seulement
 * l'interprétation des événements déjà stockés lors du prochain calcul.
 */
object SessionConfig {

    /**
     * Écart maximal entre deux morceaux pour qu'ils soient considérés comme la
     * même session d'écoute continue. Au-delà, une nouvelle session démarre.
     */
    const val SESSION_GAP_MS: Long = 20 * 60 * 1000L // 20 minutes

    /**
     * Durée de pause à partir de laquelle un événement PAUSED_LONG est enregistré
     * (voir FostivaMediaService.PlayerListener.onIsPlayingChanged).
     */
    const val PAUSE_LONG_THRESHOLD_MS: Long = 5 * 60 * 1000L // 5 minutes

    /**
     * Un retour en arrière (SEEK_BACK) de moins de 3s n'est pas comptabilisé —
     * trop susceptible d'être un ajustement accidentel de la barre de progression
     * (même seuil que celui déjà utilisé par FostivaMediaService.previous()).
     */
    const val MIN_SEEK_BACK_JUMP_MS: Long = 3_000L

    /**
     * Fostiva — Page Statistiques : au-delà de ce délai, une capture de position
     * "en attente" (voir FostivaMediaService.PlayerListener.onPositionDiscontinuity)
     * est jugée périmée — probablement issue d'une renumérotation de la file sans
     * rapport avec une vraie fin de morceau, plutôt qu'une transition réelle
     * imminente (qui suit toujours de très près, quelques millisecondes).
     */
    const val PENDING_TRANSITION_MAX_AGE_MS: Long = 2_000L

    /**
     * "Replay immédiat" (voir §9 de la relecture externe) : fin de piste → retour
     * au tout début → nouvelle lecture. Détecté a posteriori sur un événement
     * SEEK_BACK dont la position d'arrivée est proche de 0 ET dont le saut
     * représente une grande partie de la durée du morceau (i.e. le point de
     * départ du seek était proche de la fin).
     */
    const val IMMEDIATE_REPLAY_MAX_ARRIVAL_MS: Long = 3_000L
    const val IMMEDIATE_REPLAY_MIN_JUMP_RATIO: Float = 0.7f

    /** Seuil de ratio position/durée au-delà duquel une piste est considérée "lue en entier". */
    const val FULL_LISTEN_RATIO_THRESHOLD: Float = 0.9f
}