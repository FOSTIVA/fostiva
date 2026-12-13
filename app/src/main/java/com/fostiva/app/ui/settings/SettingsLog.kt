package com.fostiva.app.ui.settings

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs des Préférences (catégorie [DjLogger.Category.SETTINGS]).
 *
 * Même principe que CastLog / ShareLog / SleepTimerLog / PlayerUiLog : n'écrit rien lui-même, délègue à
 * [DjLogger] → fichier de session commun `logs/log-<horodatage>.txt`. On y trouve chaque ouverture de
 * page, chaque réglage modifié (ancienne → nouvelle valeur), chaque action (scan, exclusion de dossier,
 * demande d'autorisation, réinitialisation…) et l'effet réel de ces réglages sur le scan.
 */
@Singleton
class SettingsLog @Inject constructor(private val djLogger: DjLogger) {

    private val cat = DjLogger.Category.SETTINGS

    fun i(tag: String, message: String) = djLogger.log(cat, "[$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$tag] $message", throwable)

    fun section(title: String) = djLogger.log(cat, "── $title ──")
}