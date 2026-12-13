package com.fostiva.app.util

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fostiva — Suivi de l'état de l'application : AU PREMIER PLAN (au moins une activité visible) ou
 * EN ARRIÈRE-PLAN (aucune). Sans dépendance supplémentaire (pas de lifecycle-process) : simple
 * compteur d'activités démarrées via ActivityLifecycleCallbacks.
 *
 * Usage principal : les workers d'analyse du DJ IA (ShuffleAnalysisWorker, DjDeepAnalysisWorker)
 * ne travaillent QUE lorsque l'application est en arrière-plan — l'analyse (décodage audio,
 * spectrogrammes, inférence TFLite/ONNX) monopolise plusieurs cœurs pendant des heures, ce qui
 * faisait ramer/figer l'interface, la recherche, les stats et la lecture quand tout tournait en
 * même temps (voir [awaitBackground]).
 *
 * Une rotation d'écran ne provoque pas de faux « arrière-plan » : la nouvelle activité démarre
 * AVANT que l'ancienne ne s'arrête (le compteur passe de 1 à 2 puis à 1, jamais à 0).
 */
object AppForegroundTracker {

    private val startedActivities = AtomicInteger(0)
    private val _isForeground = MutableStateFlow(false)

    /** true tant qu'au moins une activité de l'application est visible. */
    val isForeground: StateFlow<Boolean> = _isForeground.asStateFlow()

    /**
     * À appeler UNE fois, dans Application.onCreate(). [log] reçoit chaque transition
     * (« premier plan » / « arrière-plan ») pour le journal de session.
     */
    fun register(application: Application, log: (String) -> Unit = {}) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (startedActivities.incrementAndGet() == 1) {
                    _isForeground.value = true
                    log("Application passée AU PREMIER PLAN (${activity::class.java.simpleName}) — analyse DJ IA suspendue")
                }
            }

            override fun onActivityStopped(activity: Activity) {
                if (startedActivities.decrementAndGet() <= 0) {
                    startedActivities.set(0)
                    _isForeground.value = false
                    log("Application passée EN ARRIÈRE-PLAN — analyse DJ IA autorisée")
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /**
     * Suspend tant que l'application est au premier plan ; rend la main immédiatement si elle est
     * déjà en arrière-plan. Annulable (annulation du worker → l'attente s'interrompt aussitôt).
     * Un processus démarré par WorkManager sans aucune activité est, par construction, en arrière-plan.
     */
    suspend fun awaitBackground() {
        if (_isForeground.value) _isForeground.first { !it }
    }
}