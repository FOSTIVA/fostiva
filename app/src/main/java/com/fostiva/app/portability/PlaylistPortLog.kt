package com.fostiva.app.portability

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Adaptateur de logs de la portabilité des playlists (export / import M3U et packs ZIP).
 *
 * Même principe que [com.fostiva.app.share.log.ShareLog], [com.fostiva.app.timer.SleepTimerLog] et
 * [com.fostiva.app.ui.player.PlayerUiLog] : n'écrit rien lui-même, délègue à [DjLogger]
 * (catégorie [DjLogger.Category.PORT]) → même fichier de session `logs/log-<horodatage>.txt` que le reste de
 * l'app. On peut donc recouper « l'export s'est arrêté à 14:02:11 » avec ce que faisaient la lecture, le
 * partage ou le DJ IA au même instant.
 *
 * Chaque opération (export ou import) reçoit un identifiant court `[op]` via [begin] : toutes ses lignes le
 * portent, ce qui permet de reconstituer une opération complète en filtrant sur cet identifiant.
 * Les actions purement d'interface (ouverture d'un menu, d'un dialogue) passent par [ui] et ne portent
 * pas d'identifiant d'opération.
 */
@Singleton
class PlaylistPortLog @Inject constructor(private val djLogger: DjLogger) {

    private val cat = DjLogger.Category.PORT

    @Volatile
    private var op: String = "-"

    /**
     * Démarre une nouvelle opération et renvoie son identifiant. L'epoch est écrit car les horodatages de
     * [DjLogger] n'ont pas de date.
     */
    fun begin(title: String): String {
        val now = System.currentTimeMillis()
        op = now.toString(36).takeLast(5)
        djLogger.log(cat, "[$op] === $title (epoch=$now) ===")
        return op
    }

    fun i(tag: String, message: String) = djLogger.log(cat, "[$op][$tag] $message")

    fun w(tag: String, message: String) = djLogger.logWarn(cat, "[$op][$tag] $message")

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        djLogger.logError(cat, "[$op][$tag] $message", throwable)

    /** Séparateur visuel : début d'une étape (ex. « Empreintes », « Écriture du ZIP »). */
    fun section(title: String) = djLogger.log(cat, "[$op] ── $title ──")

    /** Action d'interface sans opération en cours (menu, dialogue, sélecteur de fichier). */
    fun ui(message: String) = djLogger.log(cat, "[ui] $message")
}