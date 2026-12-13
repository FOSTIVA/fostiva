package com.fostiva.app.metadata

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs de la modification des métadonnées (catégorie [DjLogger.Category.TAGS]).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — même principe que CastLog / ShareLog / SleepTimerLog / PlayerUiLog
 * ════════════════════════════════════════════════════════════════════
 * Délègue à [DjLogger] → MÊME fichier de session que le reste de l'app (logs/log-[horodatage].txt).
 * Lire uniquement ce fichier doit suffire pour reconstituer une édition :
 *  - ouverture de l'éditeur (pistes, formats ignorés), valeurs avant/après de chaque champ ;
 *  - demande d'autorisation système (createWriteRequest) et sa réponse ;
 *  - pour chaque fichier : copie de travail, écriture des tags, relecture de vérification,
 *    mise à jour de la base, renommage / déplacement MediaStore, rafraîchissement de la file ;
 *  - file d'attente du morceau en cours de lecture (ajout, reprise, application, échec).
 */
@Singleton
class TagsLog @Inject constructor(private val djLogger: DjLogger) {

    private val cat = DjLogger.Category.TAGS

    fun i(tag: String, message: String) = djLogger.log(cat, "[$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$tag] $message", throwable)

    fun section(title: String) = djLogger.log(cat, "── $title ──")
}