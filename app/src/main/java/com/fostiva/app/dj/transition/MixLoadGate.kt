package com.fostiva.app.dj.transition

import kotlinx.coroutines.delay

/**
 * Fostiva — F-Mix : « zone sacrée ». De [com.fostiva.app.dj.analysis.DjModelConstants.MIX_HOT_BEFORE_CUT_MS] avant la coupe de A
 * jusqu'à MIX_HOT_AFTER_BRIDGE_MS après la sortie du pont, tout travail de fond (analyse profonde, décodage/rendu des mixes suivants)
 * est mis en pause : le CPU reste libre pour la lecture. Le service lecture bascule [hot] ; les workers consultent [awaitCool]
 * entre deux étapes. Objet statique (pas d'injection) pour pouvoir être appelé depuis un Worker sans changer ses dépendances.
 */
object MixLoadGate {
    @Volatile
    var hot: Boolean = false
        private set

    @Volatile
    private var reason: String = ""

    /** Renvoie true si l'état a changé (pour ne journaliser que les bascules). */
    fun setHot(value: Boolean, why: String): Boolean {
        if (hot == value) return false
        hot = value
        reason = why
        return true
    }

    fun reason(): String = reason

    /**
     * Attend (par pas de 1 s, au plus [maxWaitMs]) que la zone sacrée soit terminée. Renvoie le temps réellement attendu (ms).
     * [stopped] permet à un Worker annulé de sortir sans attendre.
     */
    suspend fun awaitCool(maxWaitMs: Long = 120_000L, stopped: () -> Boolean = { false }): Long {
        var waited = 0L
        while (hot && waited < maxWaitMs && !stopped()) {
            delay(1_000L)
            waited += 1_000L
        }
        return waited
    }
}