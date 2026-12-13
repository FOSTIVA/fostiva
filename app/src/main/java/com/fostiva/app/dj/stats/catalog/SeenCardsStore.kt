package com.fostiva.app.dj.stats.catalog

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Page Statistiques : trace la dernière fois qu'une carte donnée a été
 * affichée à l'utilisateur, pour permettre au scoring de baisser légèrement la
 * priorité d'une carte montrée très récemment (voir StatCardScorer.NOVELTY_*).
 * Volontairement minimal (SharedPreferences, pas de table Room) — cette donnée
 * n'a aucune valeur analytique, seulement une valeur d'ordonnancement UI.
 */
@Singleton
class SeenCardsStore @Inject constructor(@ApplicationContext context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("fostiva_stats_seen_cards", Context.MODE_PRIVATE)

    fun lastShownAt(cardId: String): Long = prefs.getLong(cardId, 0L)

    fun markShown(cardId: String, atMs: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(cardId, atMs).apply()
    }
}