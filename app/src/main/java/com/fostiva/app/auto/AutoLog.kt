package com.fostiva.app.auto

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs d'Android Auto (catégorie [DjLogger.Category.AUTO]).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — même principe que TagsLog / DeleteLog / ShareLog / BackgroundLog
 * ════════════════════════════════════════════════════════════════════
 * N'écrit rien lui-même : délègue à [DjLogger] → MÊME fichier de session que le reste de l'app
 * (logs/log-[horodatage].txt). On y retrouve le cycle du service Android Auto : création / destruction,
 * connexion d'un client (onGetRoot), chaque ouverture de dossier (onLoadChildren : identifiant, nombre
 * d'éléments, durée) et les erreurs de chargement.
 */
@Singleton
class AutoLog @Inject constructor(private val djLogger: DjLogger) {

    private val cat = DjLogger.Category.AUTO

    fun i(tag: String, message: String) = djLogger.log(cat, "[$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$tag] $message", throwable)

    fun section(title: String) = djLogger.log(cat, "── $title ──")
}