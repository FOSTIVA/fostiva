package com.fostiva.app.ui.tutorial

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs des tutoriels (catégorie [DjLogger.Category.TUTORIAL]).
 *
 * Même principe que SettingsLog / ShareLog / CastLog : n'écrit rien lui-même, délègue à [DjLogger] → fichier de
 * session commun `logs/log-<horodatage>.txt`. On y trouve chaque offre du tour, chaque démarrage (rapide / complet /
 * chapitre / nouveautés / reprise), chaque étape affichée, chaque saut de chapitre, chaque abandon (avec la position
 * sauvegardée), chaque fin, la bannière « nouveaux guides » et l'état réel du scan affiché pendant le tour.
 */
@Singleton
class TutorialLog @Inject constructor(private val djLogger: DjLogger) {

    private val cat = DjLogger.Category.TUTORIAL

    fun i(tag: String, message: String) = djLogger.log(cat, "[$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$tag] $message", throwable)
}