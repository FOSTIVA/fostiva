package com.fostiva.app.dj.analysis

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Fostiva — DJ IA : ANALYSE PENDANT LA CHARGE (relance automatique faite par le téléphone).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * BESOIN : le téléphone branché (typiquement la nuit) doit avancer l'analyse de la bibliothèque, même si l'application n'est pas
 * ouverte, sans solliciter la batterie ni se voir.
 *
 * PRINCIPE (sur Android, c'est WorkManager qui joue le rôle du « planificateur de tâches » d'un ordinateur) :
 *  - une tâche PÉRIODIQUE ([DjChargingKickWorker], toutes les [PERIOD_MINUTES] min au plus tôt) n'est déclenchée PAR LE SYSTÈME que si
 *    le téléphone est EN CHARGE et que la batterie n'est pas faible ([Constraints]). Elle survit au redémarrage du téléphone et à la
 *    fermeture de l'application ;
 *  - quand elle se déclenche, elle ne calcule rien : elle (re)lance l'analyse habituelle ([DjDeepAnalysisWorker.enqueueIfNotRunning],
 *    politique KEEP : une analyse déjà en cours n'est jamais interrompue ni doublée) ;
 *  - elle S'ARRÊTE TOUTE SEULE ([cancel]) dès que tout est analysé ou que l'option est désactivée ; elle est replanifiée quand de
 *    nouveaux morceaux apparaissent (voir DjDeepAnalysisWorker) ou au démarrage de l'application ([ensureScheduled]).
 *  - MODE DISCRET ([isQuiet]) : chargeur branché ET écran éteint → l'analyse ne publie ni notification de progression ni
 *    annonce « DJ prêt » (reportée au prochain passage), pour ne pas réveiller l'utilisateur.
 *
 * LIMITES : Android décide de l'heure exacte (jamais avant ~15 min) ; certains fabricants (Xiaomi, Huawei, Samsung…) restreignent les
 * tâches de fond — l'exemption d'optimisation de batterie de Fostiva (déjà proposée) aide. Sans effet quand le téléphone est débranché.
 */
object DjChargingScheduler {

    const val WORK_NAME = "dj_charging_kick"
    /** Intervalle minimal entre deux réveils (WorkManager impose 15 min au minimum). */
    const val PERIOD_MINUTES = 20L

    /** Planifie la tâche périodique (sans effet si elle l'est déjà : KEEP). À n'appeler que si l'option est activée. */
    fun ensureScheduled(context: Context, logger: DjLogger? = null) {
        val constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<DjChargingKickWorker>(PERIOD_MINUTES, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .addTag(WORK_NAME)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        logger?.log(DjLogger.Category.EXTRACTION, "[Charge] tâche périodique « $WORK_NAME » planifiée (KEEP) : toutes les ≥ $PERIOD_MINUTES min, uniquement en charge et batterie non faible")
    }

    /** Annule la tâche périodique (analyse terminée ou option désactivée). */
    fun cancel(context: Context, logger: DjLogger? = null, reason: String = "") {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        logger?.log(DjLogger.Category.EXTRACTION, "[Charge] tâche périodique « $WORK_NAME » annulée — $reason")
    }

    /** true si le téléphone est branché sur une source d'alimentation (secteur, USB, sans fil). */
    fun isCharging(context: Context): Boolean {
        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return plugged != 0
    }

    /** true si l'écran est éteint. */
    fun isScreenOff(context: Context): Boolean =
        !(context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

    /** Mode discret : chargeur branché ET écran éteint (voir doc de l'objet). */
    fun isQuiet(context: Context): Boolean = isCharging(context) && isScreenOff(context)
}

/**
 * Réveil périodique déclenché par le système pendant la charge : relance l'analyse s'il reste des morceaux à analyser, sinon
 * (ou si l'option est désactivée) s'annule. Ne fait aucun calcul lourd lui-même.
 */
class DjChargingKickWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ep = EntryPointAccessors.fromApplication(applicationContext, DjWorkerEntryPoint::class.java)
        val logger = ep.logger()
        val prefs: UserPreferences = ep.userPreferences()
        return try {
            val enabled = prefs.djChargingAnalysis.first()
            if (!enabled) {
                DjChargingScheduler.cancel(applicationContext, logger, "option désactivée dans Préférences › DJ")
                return Result.success()
            }
            if (com.fostiva.app.dj.util.DjCrashGuard(applicationContext, com.fostiva.app.dj.util.DjCrashGuard.NAMESPACE_EXTRACTION).isSuspended(com.fostiva.app.BuildConfig.VERSION_CODE)) {
                DjChargingScheduler.cancel(applicationContext, logger, "analyse suspendue après un plantage systémique (voir DjCrashGuard)")
                return Result.success()
            }
            val songs = ep.songRepository().getAllSongsByPriority().filter { !it.isMissing }
            val analyzed = ep.djFeaturesRepository().getAnalyzedSongIds()
            val remaining = songs.count { it.id !in analyzed }
            logger.log(
                DjLogger.Category.EXTRACTION,
                "[Charge] réveil du système (téléphone en charge, écran éteint=${DjChargingScheduler.isScreenOff(applicationContext)}) : " +
                        "bibliothèque=${songs.size} analysés=${analyzed.size} restants=$remaining",
            )
            if (remaining <= 0) {
                DjChargingScheduler.cancel(applicationContext, logger, "tous les morceaux sont analysés")
            } else {
                DjDeepAnalysisWorker.enqueueIfNotRunning(applicationContext)
                logger.log(DjLogger.Category.EXTRACTION, "[Charge] analyse (re)lancée en politique KEEP — une analyse déjà en cours n'est pas touchée")
            }
            Result.success()
        } catch (e: Exception) {
            logger.logError(DjLogger.Category.EXTRACTION, "[Charge] réveil en échec — nouvelle tentative au prochain passage", e)
            Result.success() // la prochaine période réessaiera ; inutile de rejouer tout de suite
        }
    }
}