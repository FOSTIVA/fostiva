package com.fostiva.app.widget

import android.content.Context
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.EntryPointAccessors
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/**
 * Fostiva — Adaptateur de logs du widget (même fichier de session que le reste de l'app, catégorie
 * [DjLogger.Category.WIDGET] — même principe que CastLog / ShareLog : aucune écriture ici, tout est
 * délégué à [DjLogger] → `logs/log-<horodatage>.txt`).
 *
 * Particularité : le code Glance ([FostivaWidgetContent], [WidgetActionCallback]) n'est pas injecté par
 * Hilt. [WidgetLog] récupère donc le [DjLogger] soit via [attach] (le receiver, lui, est injecté), soit
 * via [WidgetEntryPoint]. Si le logger est introuvable (ne devrait jamais arriver), repli sur Timber :
 * un log ne doit JAMAIS faire échouer le widget.
 *
 * [iOnChange] évite d'inonder le fichier : le widget est redessiné ~1 fois par seconde pendant la
 * lecture (barre de progression), mais on ne trace une ligne que lorsque la signature change.
 */
object WidgetLog {

    private val category = DjLogger.Category.WIDGET

    @Volatile private var logger: DjLogger? = null
    private val signatures = ConcurrentHashMap<String, String>()

    /** Appelé par le receiver (injecté par Hilt) pour éviter une résolution via EntryPoint. */
    fun attach(djLogger: DjLogger) { logger = djLogger }

    private fun resolve(context: Context?): DjLogger? {
        logger?.let { return it }
        if (context == null) return null
        return runCatching {
            EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java).djLogger()
        }.getOrNull()?.also { logger = it }
    }

    fun i(context: Context?, tag: String, message: String) {
        val l = resolve(context)
        if (l != null) l.log(category, "[$tag] $message") else Timber.tag("DJ_WIDGET").d("[$tag] $message")
    }

    fun w(context: Context?, tag: String, message: String) {
        val l = resolve(context)
        if (l != null) l.logWarn(category, "[$tag] $message") else Timber.tag("DJ_WIDGET").w("[$tag] $message")
    }

    fun e(context: Context?, tag: String, message: String, throwable: Throwable? = null) {
        val l = resolve(context)
        if (l != null) l.logError(category, "[$tag] $message", throwable)
        else Timber.tag("DJ_WIDGET").e(throwable, "[$tag] $message")
    }

    /** Écrit [message] seulement si [signature] diffère de la dernière écrite pour [key]. */
    fun iOnChange(context: Context?, key: String, signature: String, message: String) {
        if (signatures.put(key, signature) != signature) i(context, key, message)
    }

    /** Ligne de séparation pour repérer le début d'une étape dans le fichier de log. */
    fun section(context: Context?, title: String) {
        resolve(context)?.log(category, "── $title ──")
    }
}