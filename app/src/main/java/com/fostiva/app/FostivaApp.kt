package com.fostiva.app

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.WorkManager
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.util.DebugLogger
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.dj.analysis.DjChargingScheduler
import com.fostiva.app.i18n.DefaultTexts
import kotlinx.coroutines.flow.first
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber
import com.fostiva.app.BuildConfig
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.dj.util.TimberFileTree
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.share.apk.ApkSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.fostiva.app.timer.SleepTimerManager
import com.fostiva.app.util.AppForegroundTracker
import com.fostiva.app.util.AppVersion
import javax.inject.Inject

/**
 * Fostiva — Application class
 *
 * CORRECTIF MAJEUR (voir discussion — "NoSuchMethodException" sur tous les
 * @HiltWorker) : WorkManager s'auto-initialise via androidx.startup (un
 * ContentProvider cachée) AVANT que Application.onCreate() ne s'exécute — donc
 * AVANT que `workerFactory` ci-dessous ne soit injectée. Une fois initialisé
 * une première fois (même avec la configuration par défaut, sans Hilt),
 * WorkManager ignore toute tentative ultérieure de le configurer autrement —
 * ce qui explique pourquoi TOUS nos @HiltWorker (DjDeepAnalysisWorker ET
 * ShuffleAnalysisWorker) tombaient systématiquement sur la construction par
 * réflexion par défaut, qui ne sait pas gérer leurs dépendances.
 *
 * Deux changements nécessaires ENSEMBLE (l'un sans l'autre ne suffit pas) :
 *   1. AndroidManifest.xml retire l'auto-initialisation par défaut
 *      (<provider ... tools:node="remove"> sur WorkManagerInitializer).
 *   2. Ici, on appelle WorkManager.initialize(...) EXPLICITEMENT et en tout
 *      premier dans onCreate(), avec notre HiltWorkerFactory — déterministe,
 *      aucune dépendance à un mécanisme d'auto-détection implicite.
 *
 * L'implémentation de Configuration.Provider est conservée (documentation/
 * compatibilité avec d'éventuels appels internes de WorkManager qui
 * l'inspectent), mais ce n'est plus elle qui fait le travail réel désormais.
 */
@HiltAndroidApp
class FostivaApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var djLogger: DjLogger

    // NOUVEAU — minuteur d'arrêt : injecté ICI (et non seulement dans l'écran Lecture) pour que le
    // minuteur persisté soit relancé dès le démarrage du PROCESSUS, même si l'utilisateur n'ouvre
    // jamais l'onglet Lecture (voir SleepTimerManager.restoreIfAny).
    @Inject
    lateinit var sleepTimerManager: SleepTimerManager

    // NOUVEAU — partage de l'application : garde une copie de l'APK installé dans Téléchargements/Fostiva
    // (voir ApkSource.ensureDownloadCopy), pour pouvoir l'envoyer à un autre téléphone sans Internet.
    @Inject
    lateinit var apkSource: ApkSource

    // NOUVEAU — analyse du DJ pendant la charge : la tâche périodique du système est (re)planifiée dès le démarrage du PROCESSUS
    // (même sans ouvrir l'application), si l'option des préférences est activée.
    @Inject
    lateinit var userPreferences: UserPreferences

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    /**
     * INTERNATIONALISATION — enveloppe le contexte de l'application avec la langue choisie
     * (voir [LocaleManager]). Exécuté avant Hilt : la langue est lue de façon synchrone.
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleManager.wrap(base))
    }

    /**
     * AJOUT (revue de stabilité) : jusqu'ici un plantage ne laissait AUCUNE trace dans les logs (les « arrêts à l'import » n'étaient
     * visibles que par la fin brutale du fichier). Ce gestionnaire écrit l'exception et sa pile (catégorie GENERAL, vidée sur disque
     * à chaque ligne par [DjLogger]) puis laisse le gestionnaire système terminer le processus comme avant.
     */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                djLogger.logError(
                    DjLogger.Category.GENERAL,
                    "💥 PLANTAGE NON GÉRÉ — thread='${thread.name}' ${error::class.java.name}: ${error.message}",
                    error,
                )
            } catch (_: Throwable) {
                // Le journal ne doit jamais empêcher le gestionnaire système de s'exécuter.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onCreate() {
        super.onCreate()

        // Toute exception non gérée est écrite (avec sa pile) dans le fichier de logs commun AVANT la mort du processus.
        installCrashLogger()

        // ── Langue : branche le fichier de logs commun (vide les messages mis en attente avant Hilt) ──
        LocaleManager.attachLogSink { level, message ->
            when (level) {
                LocaleManager.Level.INFO -> djLogger.log(DjLogger.Category.SETTINGS, message)
                LocaleManager.Level.WARN -> djLogger.logWarn(DjLogger.Category.SETTINGS, message)
            }
        }
        LocaleManager.info(
            "Démarrage du processus — langue appliquée : ${LocaleManager.effectiveLanguage(this).code}" +
                    " (choisie par l'utilisateur : ${LocaleManager.isLanguageChosen(this)}).",
        )
        // Les noms des canaux de notification suivent la langue : recréés à chaque changement de langue.
        DefaultTexts.refresh(this)
        LocaleManager.onLanguageChanged = { language ->
            DefaultTexts.refresh(this@FostivaApp)
            LocaleManager.info("Changement de langue → ${language.code} : mise à jour des canaux de notification.")
            createNotificationChannels()
        }

        // ── Timber ───────────────────────────────────────────────────
        // NETTOYAGE DES LOGS (avant publication) : [TimberFileTree] est planté dans TOUS les builds. Il redirige chaque
        // ligne Timber (≈ 160 appels, 44 fichiers) vers le fichier de log commun [DjLogger], y compris en release :
        // c'est ce fichier que l'utilisateur joint à son e-mail de support (Préférences › Aide et diagnostic).
        // Le DebugTree (Logcat) reste réservé au debug.
        Timber.plant(TimberFileTree(djLogger))
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        // En-tête de session : de quoi comprendre le contexte en ne lisant que le fichier de log.
        djLogger.log(
            DjLogger.Category.GENERAL,
            "Fostiva ${AppVersion.NAME} · " + (if (BuildConfig.DEBUG) "debug" else "release") +
                    " · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}" +
                    " · langue ${LocaleManager.effectiveLanguage(this).code}",
        )

        // ── WorkManager — initialisation manuelle EXPLICITE (voir doc de classe) ──
        // DOIT être fait avant tout enqueue de travail ailleurs dans l'app
        // (MainActivity etc.) — c'est le cas ici puisque c'est la toute
        // première chose faite dans onCreate(), avant même la création des
        // canaux de notification.
        initializeWorkManager()

        createNotificationChannels()

        // ── Suivi premier plan / arrière-plan ─────────────────────────
        // Les workers d'analyse du DJ IA ne travaillent que lorsque l'application est en
        // arrière-plan (voir AppForegroundTracker) — enregistré tôt, avant tout démarrage de worker.
        AppForegroundTracker.register(this) { djLogger.log(DjLogger.Category.SESSION, it) }

        // ── Minuteur d'arrêt : relance d'un éventuel minuteur persisté ──
        // Un minuteur démarré dans un processus précédent doit continuer à compter (et couper la
        // musique) même si ce processus a été recréé. Sans effet s'il n'y a rien de persisté.
        sleepTimerManager.restoreIfAny()

        // ── APK : copie dans Téléchargements/Fostiva (première fois, mise à jour, ou fichier supprimé) ──
        // Hors thread principal : copie de plusieurs dizaines de Mo au plus. Erreurs écrites dans les logs (catégorie SHARE).
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { apkSource.ensureDownloadCopy() }

        // ── Analyse du DJ pendant la charge : relance automatique par le système (voir DjChargingScheduler) ──
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                if (userPreferences.djChargingAnalysis.first()) DjChargingScheduler.ensureScheduled(this@FostivaApp, djLogger)
                else djLogger.log(DjLogger.Category.EXTRACTION, "[Charge] option désactivée : aucune tâche périodique planifiée")
            }.onFailure { djLogger.logError(DjLogger.Category.EXTRACTION, "[Charge] planification au démarrage impossible", it) }
        }

        // ── Coil 2 — cache artwork ────────────────────────────────────
        // Using Coil 2 API (coil.compose dependency in build.gradle.kts)
        val imageLoader = ImageLoader.Builder(this)
            .crossfade(true)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.15)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("artwork_cache"))
                    .maxSizeBytes(50L * 1024 * 1024)
                    .build()
            }
            .apply { if (BuildConfig.DEBUG) logger(DebugLogger()) }
            .build()

        coil.Coil.setImageLoader(imageLoader)
    }

    /**
     * Initialisation explicite et déterministe de WorkManager avec
     * HiltWorkerFactory. Le try/catch protège uniquement contre le cas où
     * WorkManager aurait malgré tout déjà été initialisé ailleurs (double
     * initialisation = IllegalStateException) — ne doit normalement jamais se
     * déclencher une fois le retrait dans AndroidManifest.xml en place, mais
     * évite un crash pur si jamais ce n'était pas le cas.
     */
    private fun initializeWorkManager() {
        try {
            WorkManager.initialize(this, workManagerConfiguration)
            Timber.i("WorkManager initialisé manuellement avec HiltWorkerFactory")
        } catch (e: IllegalStateException) {
            Timber.w(
                e,
                "WorkManager déjà initialisé avant FostivaApp.onCreate() — " +
                        "vérifier que le retrait de WorkManagerInitializer dans " +
                        "AndroidManifest.xml est bien en place, sinon HiltWorkerFactory " +
                        "ne sera pas utilisée et les @HiltWorker échoueront à nouveau.",
            )
        }
    }

    /**
     * Fostiva — DJ IA v3 : crée les canaux de notification nécessaires.
     * CORRECTION (voir discussion) : le canal "fostiva_analysis" était utilisé par
     * ShuffleAnalysisWorker/l'ancien AiDjAnalysisWorker sans jamais avoir été créé —
     * sur Android 8+, les notifications postées sur un canal inexistant ne
     * s'affichent jamais. Ajout ici + nouveau canal dédié pour l'annonce "DJ IA prêt".
     */
    private fun createNotificationChannels() {
        val manager = getSystemService(android.app.NotificationManager::class.java) ?: return
        // Contexte relu à chaque appel : celui de l'application reste figé dans la langue du démarrage.
        val localized = LocaleManager.wrap(this)
        manager.createNotificationChannel(
            android.app.NotificationChannel(
                "fostiva_analysis", localized.getString(R.string.notification_channel_analysis_name),
                android.app.NotificationManager.IMPORTANCE_LOW,
            ).apply { description = localized.getString(R.string.notification_channel_analysis_desc) },
        )
        manager.createNotificationChannel(
            android.app.NotificationChannel(
                "fostiva_dj_ai", localized.getString(R.string.notification_channel_dj_ai_name),
                android.app.NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = localized.getString(R.string.notification_channel_dj_ai_desc) },
        )
    }
}