package com.fostiva.app.deletion

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs de la suppression de fichiers audio (catégorie [DjLogger.Category.DELETE]).
 *
 * Même principe que TagsLog / SettingsLog / PlayerUiLog : n'écrit rien lui-même, délègue à [DjLogger] →
 * fichier de session commun `logs/log-<horodatage>.txt`. On y suit tout le cycle : demande (menu ⋮ d'une
 * piste ou d'une sélection), page de confirmation Fostiva, dialogue système Android, fichiers réellement
 * supprimés, retrait de la file de lecture, nettoyage de la base et bilan.
 */
@Singleton
class DeleteLog @Inject constructor(private val djLogger: DjLogger) {

    private val cat = DjLogger.Category.DELETE

    fun i(tag: String, message: String) = djLogger.log(cat, "[$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$tag] $message", throwable)

    fun section(title: String) = djLogger.log(cat, "── $title ──")
}