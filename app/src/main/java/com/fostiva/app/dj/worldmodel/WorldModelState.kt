package com.fostiva.app.dj.worldmodel

/**
 * Fostiva — DJ IA : état explicite et lisible de la session en cours.
 *
 * Volontairement PAS un embedding appris (GRU) — chaque axe a un sens humain,
 * traçable dans les logs (DjLogger, catégorie WORLDMODEL), débogable sans avoir à
 * "interpréter" une boîte noire. Voir discussion de conception (arbitrage World
 * Model explicite vs GRU) dans PLAN_DJ_AI_Fostiva.md §5.
 */
data class WorldModelState(
    // ── Axes de trajectoire (dérivés des features audio des morceaux joués) ──
    val energy: Float = 0.5f,
    val valence: Float = 0.5f,
    val danceability: Float = 0.5f,

    // ── Fatigue multi-axes (0 = pas fatigué, 1 = très fatigué), décroissance exp. ──
    val artistFatigue: Map<String, Float> = emptyMap(),
    val albumFatigue: Map<String, Float> = emptyMap(),
    val genreFatigue: Map<String, Float> = emptyMap(),
    val moodFatigue: Float = 0f,
    val tempoFatigue: Float = 0f,

    // ── Historique court terme (pour l'anti-répétition, séparé de la fatigue continue) ──
    val recentSongIds: List<Long> = emptyList(),

    val sessionStartedAt: Long = System.currentTimeMillis(),
    val songsPlayedInSession: Int = 0,
) {
    companion object {
        const val RECENT_HISTORY_SIZE = 40
    }
}
