package com.fostiva.app.dj.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process

/**
 * Fostiva — DJ IA : garde-fou contre les plantages NATIFS pendant l'analyse.
 *
 * CONTEXTE (voir discussion — "Last Last", songId=800) : ce morceau précis fait
 * planter le processus ENTIER de façon parfaitement reproductible, à chaque
 * lancement, toujours au même endroit (mel-spectrogram / inférence TFLite-ONNX,
 * juste après le décodage). Aucune exception Kotlin n'est jamais catchée — ni par
 * le try/catch autour de chaque morceau, ni par le catch(Throwable) global de
 * doWork(). C'est la signature typique d'un crash NATIF (MediaCodec, TensorFlow
 * Lite ou ONNX Runtime côté JNI) : ce genre de crash tue le processus au niveau du
 * système d'exploitation, AVANT que la JVM/ART n'ait la moindre chance d'exécuter
 * un bloc catch. Impossible à intercepter depuis du code Kotlin, quel qu'il soit.
 *
 * Comme on ne peut pas empêcher ce crash au niveau code (on ne sait même pas
 * pourquoi CE fichier précis pose problème — fichier corrompu, encodage exotique,
 * bug spécifique au décodeur matériel du téléphone…), la seule protection
 * réellement efficace est de DÉTECTER après coup qu'un morceau a fait planter le
 * process, et de ne plus jamais retenter son analyse — sans quoi l'app crashe à
 * l'identique à CHAQUE lancement, indéfiniment.
 *
 * Principe ("miette de pain") : juste AVANT une opération risquée sur un morceau
 * donné, on note son songId ici de façon SYNCHRONE (commit(), jamais apply() — la
 * marque doit survivre même si le processus meurt la milliseconde suivante). Si
 * l'opération se termine — succès OU échec normalement géré (Exception catchée) —
 * on efface la marque juste après. Si le processus meurt brutalement PENDANT
 * l'opération, la marque reste écrite sur disque. Au prochain lancement, on la
 * détecte : ce morceau est mis à l'écart DÉFINITIVEMENT du DJ IA (mais reste lisible
 * normalement ailleurs dans l'app — seule l'analyse DJ IA l'ignore).
 *
 * Une instance par worker (namespace différent) pour ne jamais mélanger les
 * marques de ShuffleAnalysisWorker et DjDeepAnalysisWorker, qui peuvent tourner en
 * parallèle sur des morceaux différents.
 */
class DjCrashGuard(context: Context, namespace: String) {
    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences("dj_crash_guard_$namespace", Context.MODE_PRIVATE)

    // ── DISJONCTEUR « plantage systémique » ───────────────────────────────────────────────────────────────────────────
    // CONTEXTE (logs 2026-12-01 — build release sans règle R8 pour ONNX Runtime) : le plantage venait du CODE (chargement natif d'ONNX),
    // pas des fichiers. Chaque tentative tuait le processus, le garde mettait « le morceau fautif » à l'écart à tort (3 morceaux sains
    // perdus), et la relance automatique pendant la charge rejouait le même plantage toute la nuit.
    // RÈGLE : un vrai fichier empoisonné est isolé — les morceaux sains qui l'entourent, eux, finissent leur analyse (le compteur
    // ci-dessous repart alors à zéro). Si [SYSTEMIC_CRASH_STREAK] morceaux DIFFÉRENTS plantent d'affilée SANS aucun succès entre eux,
    // c'est le code qui est en cause : on ne condamne plus personne et on suspend l'analyse jusqu'à la version suivante de l'appli.

    /**
     * Compte un verdict « plantage » et renvoie la série en cours.
     *
     * CORRECTIF (revue de stabilité — log-20261207_172557) : la série ne comptait QUE des verdicts, pas des morceaux DIFFÉRENTS comme
     * l'annonçait le message « 2 morceaux différents d'affilée » : le MÊME songId=6636 jugé deux fois (voir [judgePendingCrash]) suffisait
     * à déclarer un « plantage systémique » et à suspendre toute l'analyse. Un verdict pour le même morceau que le dernier compté n'incrémente
     * donc plus la série.
     */
    fun registerCrashVerdict(songId: Long): Int {
        val current = prefs.getInt(KEY_CRASH_STREAK, 0)
        if (current > 0 && prefs.getLong(KEY_STREAK_LAST_SONG_ID, -1L) == songId) return current
        val n = current + 1
        prefs.edit().putInt(KEY_CRASH_STREAK, n).putLong(KEY_STREAK_LAST_SONG_ID, songId).commit()
        return n
    }

    /** Un morceau s'est terminé SANS mort du processus (succès ou échec géré) : la série de plantages repart à zéro. */
    fun noteSongCompleted() {
        if (prefs.getInt(KEY_CRASH_STREAK, 0) != 0) prefs.edit().putInt(KEY_CRASH_STREAK, 0).remove(KEY_STREAK_LAST_SONG_ID).apply()
    }

    /** true quand la série de plantages [streak] est jugée SYSTÉMIQUE (le companion est privé : le seuil passe par cette méthode). */
    fun isSystemic(streak: Int): Boolean = streak >= SYSTEMIC_CRASH_STREAK

    /** Suspend l'analyse (24 h au plus) ou jusqu'à une autre version de l'application (celle-ci a pu corriger la cause). */
    fun suspendAnalysis(versionCode: Int) {
        prefs.edit().putInt(KEY_SUSPENDED_VERSION, versionCode).putLong(KEY_SUSPENDED_UNTIL, System.currentTimeMillis() + SUSPEND_MS).commit()
    }

    fun isSuspended(versionCode: Int): Boolean =
        prefs.getInt(KEY_SUSPENDED_VERSION, -1) == versionCode && System.currentTimeMillis() < prefs.getLong(KEY_SUSPENDED_UNTIL, 0L)

    /**
     * Lève la suspension (et remet la série de plantages à zéro). Appelée UNIQUEMENT sur demande explicite de l'utilisateur
     * (« Forcer l'analyse maintenant ») : avant, ce bouton relançait un worker qui se contentait de constater la suspension et de
     * se terminer en silence — l'utilisateur n'avait aucun retour. Le disjoncteur reste actif pour la suite : si l'analyse replante
     * [SYSTEMIC_CRASH_STREAK] fois d'affilée sans aucun succès, elle est de nouveau suspendue.
     */
    fun clearSuspension() {
        prefs.edit().remove(KEY_SUSPENDED_VERSION).remove(KEY_SUSPENDED_UNTIL).remove(KEY_CRASH_STREAK).remove(KEY_STREAK_LAST_SONG_ID).commit()
    }

    /** Décision prise pour un morceau resté « en cours » quand le processus précédent est mort. */
    class Verdict(
        /** true = mettre le morceau à l'écart définitivement ; false = le reprendre normalement. */
        val blacklist: Boolean,
        /** Raison système de la mort du processus précédent (diagnostic). */
        val exitDescription: String,
        /** Explication lisible de la décision, pour le log. */
        val explanation: String,
    )

    /**
     * CORRECTIF (voir log-20261101_095849 / 102630 — 7 morceaux sains blacklistés « définitivement » : 4026, 4019, 4009,
     * 4006, 3679, 3748, 3727) : jusqu'ici TOUTE mort du processus pendant l'analyse d'un morceau valait condamnation.
     * Or les logs montrent des processus tués de l'extérieur (appli fermée/balayée, mise à jour de l'APK, kill OEM)
     * — l'un d'eux en plein « ANNULATION… worker arrêté » sans le moindre plantage. Le garde ne distingue désormais
     * un vrai plantage d'un arrêt extérieur qu'avec PREUVES, dans cet ordre :
     *   1. raison fournie par le système pour le processus précédent (ApplicationExitInfo, Android 11+) :
     *      - plantage NATIF (SIGSEGV…) → mise à l'écart immédiate (c'est la signature des vrais fichiers « empoisonnés ») ;
     *      - arrêt demandé par l'utilisateur / mise à jour de l'appli / changement d'état du paquet / sortie volontaire
     *        → AUCUNE faute du morceau, aucun « strike », il est repris ;
     *   2. tout autre cas (mémoire, signal, inconnu, Android < 11) : « strike ». Un morceau n'est écarté qu'au 2e
     *      strike CONSÉCUTIF (un vrai fichier fautif replante à l'identique ; un kill ponctuel non).
     * Les strikes sont remis à zéro dès qu'un morceau se termine sans mort du processus ([clearStrikes]).
     */
    fun judgePendingCrash(songId: Long): Verdict {
        val exit = lastProcessExit()
        // CORRECTIF (revue de stabilité — log-20261207_172557 : « strike 3/2 » puis « strike 4/2 » pour UN SEUL arrêt du processus) :
        // si le worker est relancé (REPLACE, annulation) avant que la marque « en cours » ne soit effacée, la MÊME mort de processus était
        // jugée plusieurs fois, chaque jugement ajoutant un strike → morceau sain écarté à tort et analyse suspendue. Un arrêt de processus
        // (identifié par son horodatage système) n'est jugé qu'UNE fois.
        if (exit != null && prefs.getLong(KEY_LAST_JUDGED_EXIT_TS, -1L) == exit.timestamp) {
            return Verdict(
                false,
                "${reasonLabel(exit.reason)} (code=${exit.reason}, déjà jugé)",
                "même mort de processus déjà jugée (worker relancé avant l'effacement de la marque) → aucun nouveau strike",
            )
        }
        if (exit != null) prefs.edit().putLong(KEY_LAST_JUDGED_EXIT_TS, exit.timestamp).commit()
        val code = exit?.reason
        val description = exit?.let { "${reasonLabel(it.reason)} (code=${it.reason}, statut=${it.status}, \"${it.description ?: ""}\")" }
            ?: "indisponible (Android < 11 ou historique vide)"
        return when {
            code == ApplicationExitInfo.REASON_CRASH_NATIVE ->
                Verdict(true, description, "plantage natif confirmé par le système → mise à l'écart immédiate")
            code != null && isExternalStop(code) ->
                Verdict(false, description, "arrêt extérieur (pas une faute du morceau) → morceau repris, aucun strike")
            else -> {
                val strikes = addStrike(songId)
                if (strikes >= MAX_STRIKES) {
                    Verdict(true, description, "strike $strikes/$MAX_STRIKES consécutifs sur ce morceau → mise à l'écart")
                } else {
                    Verdict(false, description, "cause non déterminée, strike $strikes/$MAX_STRIKES → morceau repris (écarté au prochain échec identique)")
                }
            }
        }
    }

    /** À appeler quand [songId] se termine sans que le processus soit mort (succès OU échec géré). */
    fun clearStrikes(songId: Long) {
        if (prefs.getLong(KEY_STRIKE_SONG_ID, -1L) == songId) {
            prefs.edit().remove(KEY_STRIKE_SONG_ID).remove(KEY_STRIKE_COUNT).apply()
        }
    }

    private fun addStrike(songId: Long): Int {
        val sameSong = prefs.getLong(KEY_STRIKE_SONG_ID, -1L) == songId
        val count = (if (sameSong) prefs.getInt(KEY_STRIKE_COUNT, 0) else 0) + 1
        prefs.edit().putLong(KEY_STRIKE_SONG_ID, songId).putInt(KEY_STRIKE_COUNT, count).commit()
        return count
    }

    /**
     * Copie des seuls champs utiles d'un [ApplicationExitInfo] (API 30+). Tous les appels à l'API 30 sont confinés dans
     * [lastProcessExit], derrière la garde `SDK_INT >= R` : le reste de la classe (minSdk 26) n'utilise que cette copie, sans
     * erreur de lint « Call requires API level 30 ».
     */
    private class ExitSnapshot(val reason: Int, val status: Int, val description: String?, val timestamp: Long)

    /** Dernière sortie enregistrée par le système pour NOTRE paquet (le processus mort juste avant celui-ci) ; null avant Android 11. */
    private fun lastProcessExit(): ExitSnapshot? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = am.getHistoricalProcessExitReasons(appContext.packageName, 0, 3)
                .firstOrNull { it.processName == appContext.packageName }
                ?: am.getHistoricalProcessExitReasons(appContext.packageName, 0, 1).firstOrNull()
            info?.let { ExitSnapshot(it.reason, it.status, it.description, it.timestamp) }
        } catch (_: Exception) {
            null
        }
    }

    private fun isExternalStop(reason: Int): Boolean = when (reason) {
        ApplicationExitInfo.REASON_USER_REQUESTED,
        ApplicationExitInfo.REASON_USER_STOPPED,
        ApplicationExitInfo.REASON_EXIT_SELF,
        ApplicationExitInfo.REASON_PERMISSION_CHANGE,
        ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        ApplicationExitInfo.REASON_FREEZER,
            // CORRECTIF (revue de stabilité) : « MEMOIRE_INSUFFISANTE » = le système a tué le processus d'arrière-plan faute de mémoire
            // (pression générale, autres applications) — pas un plantage du fichier. Dans les logs : 32 morts de ce type, 8 morceaux sains
            // écartés à tort (« Trop beau », « Kukere », « Hymn for the Weekend »…) et une suspension de l'analyse.
        ApplicationExitInfo.REASON_LOW_MEMORY -> true
        else -> false
    }

    private fun reasonLabel(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "PLANTAGE_NATIF"
        ApplicationExitInfo.REASON_CRASH -> "EXCEPTION_NON_GEREE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "MEMOIRE_INSUFFISANTE"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNAL_SYSTEME"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "ARRET_DEMANDE_UTILISATEUR"
        ApplicationExitInfo.REASON_USER_STOPPED -> "UTILISATEUR_ARRETE"
        ApplicationExitInfo.REASON_EXIT_SELF -> "SORTIE_VOLONTAIRE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "CHANGEMENT_PERMISSION"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDANCE_MORTE"
        ApplicationExitInfo.REASON_FREEZER -> "GEL_SYSTEME"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "RESSOURCES_EXCESSIVES"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "ECHEC_INITIALISATION"
        ApplicationExitInfo.REASON_OTHER -> "AUTRE"
        ApplicationExitInfo.REASON_UNKNOWN -> "INCONNU"
        else -> "CODE_$reason"
    }

    /**
     * Identifie CE processus (pid + instant de démarrage). Un crash natif tue le processus : au
     * lancement suivant le jeton est différent. Un simple redémarrage du WORKER (WorkManager
     * arrête puis relance les travaux longs toutes les ~10 minutes) reste dans le MÊME processus :
     * jeton identique — ce n'est PAS un crash.
     *
     * CORRECTIF (voir logs du 05/10 — « CRASH DÉTECTÉ » à intervalles de 10 minutes pile, songs
     * 527/568/1521/2637 mis à l'écart pour de bon alors qu'ils s'analysaient normalement) : lors d'un
     * redémarrage du worker, l'ANCIENNE instance finissait encore son morceau pendant que la
     * NOUVELLE lisait la marque « en cours » et la prenait pour un crash.
     */
    private fun processToken(): String = "${Process.myPid()}:${Process.getStartElapsedRealtime()}"

    fun markPending(songId: Long) {
        prefs.edit()
            .putLong(KEY_PENDING_SONG_ID, songId)
            .putString(KEY_PENDING_OWNER, processToken())
            .commit()
    }

    /**
     * [songId] : n'efface la marque que si elle concerne toujours CE morceau. Si une autre instance
     * du worker a posé sa propre marque entre-temps (chevauchement lors d'un redémarrage), on ne
     * l'efface surtout pas — ce serait lui retirer sa protection contre un vrai crash.
     * Sans argument : efface sans condition (traitement d'un vrai crash détecté).
     */
    fun clearPending(songId: Long? = null) {
        if (songId != null && prefs.getLong(KEY_PENDING_SONG_ID, -1L) != songId) return
        prefs.edit().remove(KEY_PENDING_SONG_ID).remove(KEY_PENDING_OWNER).commit()
    }

    /**
     * À appeler UNE FOIS en tout début de session/run pour SAVOIR s'il y a un morceau
     * resté "en cours" depuis le lancement précédent — sans effacer la marque. C'est
     * volontairement à l'appelant de le faire, et SEULEMENT après avoir fini de traiter
     * ce morceau sans encombre (voir CORRECTIF ci-dessous).
     *
     * CORRECTIF (voir discussion — "ça crash encore plus vite qu'avant") : la version
     * précédente de cette méthode effaçait la marque IMMÉDIATEMENT à la lecture, avant
     * même que l'appelant ait eu la moindre chance de traiter/enregistrer la mise à
     * l'écart du morceau. Or ce traitement (probeAudioFormat notamment, qui touche le
     * MÊME fichier problématique) peut LUI-MÊME planter le processus. Dans ce cas, la
     * marque était déjà perdue → le morceau redevenait "normal" au lancement suivant →
     * repris par le pipeline habituel → nouveau crash → nouvelle marque → et ainsi de
     * suite, en boucle infinie, un cran plus tôt à chaque fois puisque le point de
     * défaillance se déplaçait aléatoirement selon l'endroit exact où ça plantait.
     * Résultat observé : des crashs de plus en plus rapides, sans jamais voir apparaître
     * le message "⚠ CRASH DÉTECTÉ" dans les logs. Le morceau n'était en réalité JAMAIS
     * mis à l'écart pour de bon. Voir DjDeepAnalysisWorker.handlePoisonedSong() pour la
     * séquence corrigée (marquer en base AVANT tout le reste, diagnostiquer seulement
     * après, et n'effacer la marque qu'une fois cette écriture confirmée réussie).
     */
    fun peekPendingCrash(): Long? {
        val songId = prefs.getLong(KEY_PENDING_SONG_ID, -1L).takeIf { it != -1L } ?: return null
        // Marque posée par CE processus : un worker précédent est encore en train de finir (ou vient
        // d'être annulé) — personne n'a planté. Une marque d'un autre processus (ou ancienne, sans
        // propriétaire) = le processus est mort pendant l'analyse : vrai crash.
        if (prefs.getString(KEY_PENDING_OWNER, null) == processToken()) return null
        return songId
    }

    /** true si une marque existe MAIS appartient au processus courant (redémarrage de worker, pas un crash). */
    fun hasPendingFromThisProcess(): Boolean =
        prefs.getLong(KEY_PENDING_SONG_ID, -1L) != -1L && prefs.getString(KEY_PENDING_OWNER, null) == processToken()

    companion object {
        /** Espace de noms de la garde du pipeline principal (DjDeepAnalysisWorker) — partagé avec l'écran de réglages. */
        const val NAMESPACE_EXTRACTION = "extraction"

        /** Espace de noms de la garde de ShuffleAnalysisWorker (bpm/tonalité autonome). */
        const val NAMESPACE_SHUFFLE = "shuffle"

        private const val KEY_PENDING_SONG_ID = "pending_song_id"
        private const val KEY_PENDING_OWNER = "pending_owner"
        private const val KEY_STRIKE_SONG_ID = "strike_song_id"
        private const val KEY_STRIKE_COUNT = "strike_count"
        /** Nombre de morts consécutives (cause non prouvée) sur le même morceau avant mise à l'écart. */
        private const val MAX_STRIKES = 2
        private const val SYSTEMIC_CRASH_STREAK = 2
        private const val SUSPEND_MS = 24L * 60 * 60 * 1000
        private const val KEY_CRASH_STREAK = "crash_streak"
        private const val KEY_STREAK_LAST_SONG_ID = "crash_streak_last_song_id"
        private const val KEY_LAST_JUDGED_EXIT_TS = "last_judged_exit_timestamp"
        private const val KEY_SUSPENDED_UNTIL = "suspended_until"
        private const val KEY_SUSPENDED_VERSION = "suspended_version"
    }
}