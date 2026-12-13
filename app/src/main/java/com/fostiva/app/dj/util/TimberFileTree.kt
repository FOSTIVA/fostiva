package com.fostiva.app.dj.util

import android.util.Log
import com.fostiva.app.dj.util.DjLogger.Category
import timber.log.Timber

/**
 * Fostiva — Pont Timber → fichier de log commun ([DjLogger]).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — branché dans TOUS les builds (debug ET release) par FostivaApp.onCreate()
 * ════════════════════════════════════════════════════════════════════
 * POURQUOI : ≈ 160 appels `Timber.x(...)` répartis dans 44 fichiers n'écrivaient QUE dans Logcat, et seulement en debug
 * (Timber n'était planté qu'avec `BuildConfig.DEBUG`). En release, ces lignes disparaissaient : impossible de les retrouver
 * dans le fichier de log qu'un utilisateur envoie au support (Préférences › Aide et diagnostic). Ce « tree » les redirige
 * vers le MÊME fichier de session `logs/log-<horodatage>.txt` que tout le reste (aucun appel à modifier).
 *
 * FORMAT d'une ligne : `[HH:mm:ss.SSS] [CATÉGORIE] [Classe] message` — niveau WARN préfixé « ⚠ », niveau ERROR préfixé
 * « ✗ ERREUR — » (comme [DjLogger.logWarn] / [DjLogger.logError]). La trace d'une exception fait déjà partie du message
 * fourni par Timber (voir Timber.Tree.prepareLog) : elle n'est donc pas ajoutée une seconde fois.
 *
 * GARDES ANTI-BOUCLE (deux niveaux) :
 *  1. les lignes que [DjLogger] envoie lui-même à Logcat via Timber (tag « DJ_… », debug seulement) sont IGNORÉES ici :
 *     elles sont déjà dans le fichier ;
 *  2. un indicateur par thread empêche toute ré-entrée : si l'écriture du fichier échoue et que [DjLogger] appelle Timber.w,
 *     cette ligne n'est pas renvoyée vers le fichier (elle resterait sinon en boucle).
 *
 * CATÉGORIE : déduite de la classe appelante (voir [categoryFor]) pour que les lignes se retrouvent avec celles du même
 * module (CAST, SHUFFLE, WIDGET…) ; à défaut [DjLogger.Category.GENERAL].
 */
class TimberFileTree(private val djLogger: DjLogger) : Timber.Tree() {

    /** Vrai pendant qu'une ligne est en cours d'écriture sur ce thread (garde anti-boucle n° 2). */
    private val writing = ThreadLocal<Boolean>()

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        // Garde n° 1 : lignes de DjLogger lui-même (déjà dans le fichier).
        if (tag != null && tag.startsWith(DjLogger.TIMBER_TAG_PREFIX)) return
        // Garde n° 2 : ré-entrée sur le même thread.
        if (writing.get() == true) return
        writing.set(true)
        try {
            val callerFqcn = callerClassName()
            val simple = (tag ?: callerFqcn.substringAfterLast('.')).ifBlank { "?" }
            val category = categoryFor(callerFqcn)
            val line = "[$simple] $message"
            when {
                priority >= Log.ERROR -> djLogger.logError(category, line, null)
                priority == Log.WARN -> djLogger.logWarn(category, line)
                else -> djLogger.log(category, line)
            }
        } catch (_: Throwable) {
            // Un journal ne doit JAMAIS faire planter l'application.
        } finally {
            writing.set(false)
        }
    }

    /**
     * Nom complet de la classe qui a appelé Timber : première frame de la pile hors Timber, hors ce tree, hors Thread.
     * Les classes anonymes / lambdas (`Foo$bar$1`) sont ramenées à leur classe englobante (`Foo`).
     */
    private fun callerClassName(): String {
        val self = TimberFileTree::class.java.name
        val frame = Throwable().stackTrace.firstOrNull { f ->
            val n = f.className
            !n.startsWith("timber.log.") && !n.startsWith(self) && !n.startsWith("java.lang.Thread") && !n.startsWith("kotlin.")
        } ?: return "?"
        return frame.className.substringBefore('$')
    }

    /** Catégorie du fichier de log la plus proche du module de la classe appelante. */
    private fun categoryFor(fqcn: String): Category {
        return when {
            ".cast." in fqcn || fqcn.endsWith("CastViewModel") || fqcn.endsWith("CastRepository") -> Category.CAST
            ".widget." in fqcn -> Category.WIDGET
            ".shuffle." in fqcn -> Category.SHUFFLE
            ".dj.transition." in fqcn -> Category.TRANSITION
            ".dj.stats." in fqcn -> Category.STATS
            ".dj.analysis." in fqcn || ".fostiva.app.ai." in fqcn -> Category.EXTRACTION
            ".dj." in fqcn -> Category.SESSION
            ".audio.Eq" in fqcn || ".audio.Biquad" in fqcn || ".audio.EqualizerManager" in fqcn || ".audio.EqualizerController" in fqcn -> Category.EQUALIZER
            ".audio.QueueManager" in fqcn -> Category.QUEUE
            ".audio." in fqcn || fqcn.endsWith("PlayerViewModel") -> Category.PLAYBACK
            ".share." in fqcn -> Category.SHARE
            ".auto." in fqcn -> Category.AUTO
            ".timer." in fqcn -> Category.TIMER
            ".metadata." in fqcn -> Category.TAGS
            ".portability." in fqcn -> Category.PORT
            ".deletion." in fqcn -> Category.DELETE
            ".ui.background." in fqcn -> Category.BACKGROUND
            ".ui.settings." in fqcn || fqcn.endsWith("SettingsViewModel") -> Category.SETTINGS
            ".scanner." in fqcn || ".data.repository." in fqcn || fqcn.endsWith("ArtworkExtractor") ||
                    fqcn.endsWith("AudioLibraryIndex") || fqcn.endsWith("LibraryViewModel") || fqcn.endsWith("BrowseViewModel") -> Category.LIBRARY
            ".ui." in fqcn -> Category.UI
            else -> Category.GENERAL
        }
    }
}