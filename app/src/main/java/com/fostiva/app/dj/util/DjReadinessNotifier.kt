package com.fostiva.app.dj.util

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import com.fostiva.app.MainActivity
import com.fostiva.app.R
import com.fostiva.app.dj.analysis.DjReadiness
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.util.NotificationBranding
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/*
 * Fostiva - DJ IA v3 : rend visible a l'utilisateur ce qui se passe en arriere-plan.
 * Deux canaux distincts :
 *   - "fostiva_analysis" (silencieux, ongoing) : UNE SEULE notification de progression pour toute l'analyse
 *     (identifiant [PROGRESS_NOTIFICATION_ID]) ; seul DjDeepAnalysisWorker la publie. ShuffleAnalysisWorker ne publie plus la sienne
 *     (c'etait la 2e notification, d'identifiant different, qui s'affichait en double).
 *   - "fostiva_dj_ai" (une seule fois, non silencieuse) : annonce "DJ IA pret", postee
 *     uniquement au moment ou le seuil de disponibilite est franchi pour la premiere
 *     fois (jamais repetee - voir SharedPreferences ci-dessous).
 *
 * CHIFFRES AFFICHES = TOTAUX REELS (et non le « reste a faire ») : « analyses / bibliotheque entiere ». Le worker transmet
 * le compteur de sa session et le nombre de pistes restantes AU DEBUT du lot ; on en deduit le total deja analyse
 * (bibliotheque - restantes au debut + analysees depuis). Le nombre ne repart donc jamais de zero d'un lot a l'autre.
 * Toutes les notifications passent par NotificationBranding (icone, couleur et grande icone de l'application).
 */
@Singleton
class DjReadinessNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val logger: DjLogger,
) {
    companion object {
        private const val PROGRESS_CHANNEL = "fostiva_analysis"
        private const val READY_CHANNEL = "fostiva_dj_ai"

        /** Identifiant UNIQUE de la notification de progression de l'analyse (un seul indicateur pour l'utilisateur). */
        const val PROGRESS_NOTIFICATION_ID = 9003
        private const val READY_NOTIFICATION_ID = 9004
        private const val PREFS_NAME = "dj_readiness_prefs"
        private const val KEY_ALREADY_NOTIFIED = "dj_ready_notified"

        /** La progression n'est journalisee que tous les 5 % (la notification est mise a jour bien plus souvent). */
        private const val LOG_STEP_PERCENT = 5
    }

    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val notificationManager: NotificationManager? by lazy {
        context.getSystemService(NotificationManager::class.java)
    }

    /** Dernier palier (en %) ecrit dans le journal, pour ne pas le saturer. -1 = rien encore ecrit. */
    @Volatile private var lastLoggedBucket = -1

    /** true tant qu'une notification de progression est affichee (evite de journaliser chaque retrait « a vide »). */
    @Volatile private var progressShown = false

    /** Appui sur la notification : ouvre l'application (meme geste que la notification de partage). */
    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Publie (ou met a jour) l'unique notification de progression.
     *
     * @param analyzedInSession      pistes analysees depuis le debut du lot en cours (compteur du worker)
     * @param remainingAtBatchStart  pistes encore a analyser AU DEBUT du lot (constant pendant le lot)
     * @param librarySize            taille de la bibliotheque
     */
    fun postProgress(analyzedInSession: Int, remainingAtBatchStart: Int, librarySize: Int) {
        try {
            val manager = notificationManager ?: return
            val total = librarySize.coerceAtLeast(0)
            val done = realDone(analyzedInSession, remainingAtBatchStart, total)
            manager.notify(PROGRESS_NOTIFICATION_ID, buildProgressNotification(done, total))
            progressShown = true
            logProgress(done, total, analyzedInSession, remainingAtBatchStart)
        } catch (e: Exception) {
            logger.logWarn(DjLogger.Category.EXTRACTION, "Notification de progression : echec d'affichage — ${e::class.simpleName}: ${e.message}")
        }
    }

    /** Retire la notification de progression (analyse terminee, ou mode discret). */
    fun cancelProgress(reason: String) {
        try {
            val wasShown = progressShown
            progressShown = false
            notificationManager?.cancel(PROGRESS_NOTIFICATION_ID)
            lastLoggedBucket = -1
            if (wasShown) logger.log(DjLogger.Category.EXTRACTION, "Notification de progression retiree — $reason")
        } catch (e: Exception) {
            logger.logWarn(DjLogger.Category.EXTRACTION, "Notification de progression : echec de retrait ($reason) — ${e::class.simpleName}: ${e.message}")
        }
    }

    /** Total REEL deja analyse, borne a [0, total]. */
    private fun realDone(analyzedInSession: Int, remainingAtBatchStart: Int, total: Int): Int =
        (total - remainingAtBatchStart + analyzedInSession).coerceIn(0, total)

    private fun logProgress(done: Int, total: Int, analyzedInSession: Int, remainingAtBatchStart: Int) {
        if (total <= 0) return
        val bucket = (done * 100L / total).toInt() / LOG_STEP_PERCENT
        if (bucket == lastLoggedBucket) return
        lastLoggedBucket = bucket
        logger.log(
            DjLogger.Category.EXTRACTION,
            "Notification de progression : $done / $total pistes analysees (${done * 100L / total} %) — " +
                    "details : session=$analyzedInSession, restantes au debut du lot=$remainingAtBatchStart, bibliotheque=$total",
        )
    }

    /** Notification "ongoing" affichee pendant toute la duree de l'analyse profonde. */
    private fun buildProgressNotification(done: Int, total: Int): Notification {
        val localized = LocaleManager.wrap(context)
        val text = when {
            total <= 0 -> localized.getString(R.string.dj_progress_preparing)
            done >= total -> localized.getString(R.string.dj_progress_finalizing)
            else -> localized.getString(R.string.dj_progress_running, done, total)
        }
        val builder = NotificationCompat.Builder(context, PROGRESS_CHANNEL)
            .setContentTitle(localized.getString(R.string.notification_dj_title))
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        NotificationBranding.apply(builder, context)
        if (total > 0 && done < total) {
            builder.setProgress(total, done, false)
        }
        return builder.build()
    }

    /**
     * A appeler apres chaque lot d'analyse. Poste la notification "DJ IA pret" UNE
     * SEULE fois dans la vie de l'installation (persiste via SharedPreferences).
     */
    fun notifyIfJustBecameReady(analyzedCount: Int, indexedCount: Int, librarySize: Int) {
        // Règle unique (voir DjReadiness) : 70 % de la bibliothèque analysée OU 4 000 morceaux, et index à jour.
        if (!DjReadiness.evaluate(analyzedCount, indexedCount, librarySize).ready) return
        if (prefs.getBoolean(KEY_ALREADY_NOTIFIED, false)) return

        val localized = LocaleManager.wrap(context)
        val builder = NotificationCompat.Builder(context, READY_CHANNEL)
            .setContentTitle(localized.getString(R.string.notification_dj_ready_title))
            .setContentText(localized.getString(R.string.notification_dj_ready_text))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        NotificationBranding.apply(builder, context)

        notificationManager?.notify(READY_NOTIFICATION_ID, builder.build())
        prefs.edit().putBoolean(KEY_ALREADY_NOTIFIED, true).apply()
        logger.log(
            DjLogger.Category.EXTRACTION,
            "Notification « DJ IA pret » envoyee (une seule fois) — analyses=$analyzedCount, indexes=$indexedCount, bibliotheque=$librarySize",
        )
    }

    /** Utilitaire debug/reglages : force une nouvelle notification "pret" au prochain seuil franchi. */
    fun resetNotifiedFlag() {
        prefs.edit().putBoolean(KEY_ALREADY_NOTIFIED, false).apply()
        logger.log(DjLogger.Category.EXTRACTION, "Indicateur « DJ IA pret deja annonce » remis a zero (nouvelle annonce au prochain seuil franchi)")
    }
}