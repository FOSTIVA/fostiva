package com.fostiva.app.ui.player

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs de l'écran Lecture (barre d'actions du haut, bouton Notube…).
 *
 * Même principe que CastLog / ShareLog / SleepTimerLog : délègue à [DjLogger] (catégorie
 * [DjLogger.Category.UI]) → même fichier de session que le reste de l'app.
 */
@Singleton
class PlayerUiLog @Inject constructor(private val djLogger: DjLogger) {

    private val cat = DjLogger.Category.UI

    fun i(tag: String, message: String) = djLogger.log(cat, "[$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$tag] $message", throwable)

    fun section(title: String) = djLogger.log(cat, "── $title ──")
}