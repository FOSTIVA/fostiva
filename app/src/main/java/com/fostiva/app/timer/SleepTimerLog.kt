package com.fostiva.app.timer

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs du minuteur d'arrêt.
 *
 * Même principe que [com.fostiva.app.cast.CastLog] et
 * [com.fostiva.app.share.log.ShareLog] : n'écrit rien lui-même, délègue à [DjLogger]
 * (catégorie [DjLogger.Category.TIMER]) → même fichier de session `logs/log-<horodatage>.txt`
 * que le reste de l'app. Un seul fichier trié par horodatage permet donc de recouper
 * « le minuteur s'est déclenché à 23:41:07 » avec ce que faisaient la lecture, le cast ou
 * le DJ IA à cet instant précis.
 */
@Singleton
class SleepTimerLog @Inject constructor(private val djLogger: DjLogger) {

    private val cat = DjLogger.Category.TIMER

    fun i(tag: String, message: String) = djLogger.log(cat, "[$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$tag] $message", throwable)

    /** Séparateur visuel : début d'une étape (ex. « Démarrage », « Expiration »). */
    fun section(title: String) = djLogger.log(cat, "── $title ──")

    /** Délimite une opération complète. L'epoch est écrit car les horodatages de DjLogger n'ont pas de date. */
    fun banner(title: String) =
        djLogger.log(cat, "=== $title (epoch=${System.currentTimeMillis()}) ===")
}