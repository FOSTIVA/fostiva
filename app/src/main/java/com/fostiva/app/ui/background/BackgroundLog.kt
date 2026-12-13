package com.fostiva.app.ui.background

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs des fonds d'écran (catégorie [DjLogger.Category.BACKGROUND]).
 *
 * Même principe que SettingsLog / PlayerUiLog / WidgetLog : n'écrit rien lui-même, délègue à [DjLogger] →
 * fichier de session commun `logs/log-<horodatage>.txt`. On y trouve : import / retrait du fond personnalisé,
 * mode de fond choisi, scène « spotlights » (palette retenue, transition de palette, tempo utilisé) et
 * décision de fond de la page Lecture.
 */
@Singleton
class BackgroundLog @Inject constructor(private val djLogger: DjLogger) {

    private val cat = DjLogger.Category.BACKGROUND

    fun i(tag: String, message: String) = djLogger.log(cat, "[$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$tag] $message", throwable)

    fun section(title: String) = djLogger.log(cat, "── $title ──")
}