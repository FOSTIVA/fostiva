package com.fostiva.app.cast

import com.fostiva.app.dj.util.DjLogger

/**
 * Fostiva — CastLog
 *
 * Petit adaptateur au-dessus de [DjLogger] pour le module de diffusion Sonos
 * (voir discussion : "réutilise le même système de logs en fichier txt déjà
 * existant et utilisé par le DJ IA et analyses").
 *
 * Toute la télémétrie de découverte/diffusion — [SpeakerDiscoveryService],
 * [LocalHttpServer], [UPnPController], [CastBridge] — part maintenant vers
 * DjLogger (catégorie [DjLogger.Category.CAST]) au lieu d'un fichier texte
 * séparé : même fichier de session (`logs/log-<horodatage>.txt`) que le DJ IA
 * et les analyses. Ça permet de corréler facilement, sur un seul et même
 * fichier trié par horodatage, une tentative de diffusion Sonos avec ce qui
 * se passait côté lecture/DJ IA au même moment (ex : le DJ IA a-t-il changé
 * de morceau juste avant que la diffusion échoue ?).
 *
 * Cet adaptateur n'écrit rien lui-même : il délègue entièrement à DjLogger et
 * ne fait que garder l'API pratique (tag + message, section/banner) déjà en
 * place dans ce module, pour limiter le risque d'erreur de recopie.
 */
class CastLog(
    private val djLogger: DjLogger,
    private val defaultTag: String,
) {
    private val category = DjLogger.Category.CAST

    fun i(tag: String = defaultTag, message: String) = djLogger.log(category, "[$tag] $message")
    fun d(tag: String = defaultTag, message: String) = djLogger.log(category, "[$tag] $message")
    fun w(tag: String = defaultTag, message: String) = djLogger.logWarn(category, "[$tag] $message")

    fun e(tag: String = defaultTag, message: String, throwable: Throwable? = null) =
        djLogger.logError(category, "[$tag] $message", throwable)

    /** Bloc de séparation visuel pour repérer le début d'une étape dans le fichier de log. */
    fun section(title: String) = djLogger.log(category, "── $title ──")

    /** Bloc pour délimiter le début/fin d'une opération complète (découverte, cast, etc.). */
    fun banner(title: String) = djLogger.log(category, "=== $title ===")
}