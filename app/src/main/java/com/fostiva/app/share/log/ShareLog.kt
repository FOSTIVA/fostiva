package com.fostiva.app.share.log

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs du partage de musique (même fichier de session que le reste de l'app,
 * catégorie [DjLogger.Category.SHARE], même principe que CastLog).
 *
 * Chaque ligne est préfixée par l'identifiant de session `[sid]` : le MÊME identifiant est écrit dans
 * les logs des deux téléphones, ce qui permet de recouper les deux fichiers .txt d'un même transfert.
 * Les horodatages de DjLogger n'ont pas de date : [banner] écrit donc aussi l'heure epoch complète.
 */
@Singleton
class ShareLog @Inject constructor(private val djLogger: DjLogger) {

    @Volatile
    private var sid: String = "-"

    private val cat = DjLogger.Category.SHARE

    fun setSession(id: String) { sid = id }

    fun i(tag: String, message: String) = djLogger.log(cat, "[$sid][$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$sid][$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$sid][$tag] $message", throwable)

    fun section(title: String) = djLogger.log(cat, "[$sid] ── $title ──")

    fun banner(title: String) =
        djLogger.log(cat, "[$sid] === $title (epoch=${System.currentTimeMillis()}) ===")
}