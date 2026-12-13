package com.fostiva.app.dj.ui

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.fostiva.app.R
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.analysis.DjChargingScheduler
import com.fostiva.app.dj.analysis.DjDeepAnalysisWorker
import com.fostiva.app.dj.analysis.DjReadiness
import com.fostiva.app.dj.data.dao.DjKnnEdgeDao
import com.fostiva.app.dj.data.dao.DjSongFeaturesDao
import com.fostiva.app.dj.ranking.PersonalizationEngine
import com.fostiva.app.dj.util.DjAnalysisProgress
import com.fostiva.app.dj.util.DjCrashGuard
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.dj.util.DjProgressTracker
import com.fostiva.app.i18n.UiText
import com.fostiva.app.shuffle.ShuffleAnalysisWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import com.fostiva.app.util.DeviceCapability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Fostiva — DJ IA v3 : state holder pour la section réglages "DJ IA". Isolation
 * respectée (voir PLAN_DJ_AI_Fostiva.md §0.1) : seul point de contact entre l'écran
 * de réglages et le module dj/.
 *
 * CORRECTIF (voir discussion) : la taille de bibliothèque affichée suit maintenant
 * en continu songRepository.observeAllSongs() (comme la découverte de la
 * médiathèque), pas seulement la dernière valeur rapportée par le worker.
 *
 * REFONTE PRÉFÉRENCES : sert maintenant DEUX sous-pages — « DJ IA » ([DjSettingsPage] : progression,
 * analyse, diagnostic) et « Personnalisation et statistiques » (réinitialisation de la personnalisation,
 * déplacée depuis l'ancienne carte DJ IA). Chaque action est journalisée (catégorie SETTINGS).
 *
 * REVUE DE STABILITÉ (avant première publication) : les compteurs viennent de la source unique [DjReadiness.countsOf] (morceaux actifs /
 * analysés utilisables / ignorés), plus de dénominateur ni de lignes orphelines qui divergent ; l'état « en pause : application au premier
 * plan » et « suspendue » sont exposés ; « Forcer l'analyse » lève la suspension, évite les appuis répétés (chacun annulait le précédent)
 * et journalise l'état complet avant/après.
 *
 * DIAGNOSTIC AJOUTÉ (voir discussion — "le worker ne démarre jamais") : expose
 * l'état RÉEL rapporté par WorkManager lui-même (ENQUEUED/RUNNING/FAILED/...),
 * indépendant de nos propres logs — permet de savoir si le système a même
 * essayé de lancer le worker, plutôt que de deviner.
 */
@HiltViewModel
class DjSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val progressTracker: DjProgressTracker,
    private val songRepository: SongRepository,
    private val personalizationEngine: PersonalizationEngine,
    private val logger: DjLogger,
    private val userPreferences: UserPreferences,
    private val featuresDao: DjSongFeaturesDao,
    private val knnEdgeDao: DjKnnEdgeDao,
) : ViewModel() {

    /**
     * COMPTEURS (voir [DjReadiness.countsOf] — source unique, la même que celle du worker) : lus DIRECTEMENT dans la base, donc exacts
     * dès l'ouverture de la page (le suivi du worker repart à zéro à chaque lancement de l'application et ne sert qu'aux états
     * « en cours / en pause »). Bibliothèque = morceaux actifs ; analysés = actifs avec embedding exploitable ; ignorés = actifs traités
     * mais inutilisables. Le statut « prêt » applique la règle unique [DjReadiness].
     */
    /** Lignes (song_id, embedding exploitable ?) de dj_song_features — observables, légères (aucun embedding chargé). */
    private val analyzedRows = featuresDao.observeAnalyzedRows()

    /** Morceaux ACTIFS (fichier présent) = la bibliothèque. Même définition que le worker (getAllSongsByPriority exclut les manquants). */
    private val activeIds = songRepository.observeAllSongs()
        .map { songs -> songs.filter { !it.isMissing }.mapTo(HashSet()) { it.id } as Set<Long> }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    /** Morceaux indexés (graphe de voisinage) : relus chaque fois que le nombre de lignes analysées change. */
    private val indexedFromDb = analyzedRows
        .map { it.size }
        .distinctUntilChanged()
        .conflate()
        .map { try { knnEdgeDao.countIndexedSongs() } catch (e: Exception) { 0 } }
        .flowOn(Dispatchers.IO)

    /** Garde du pipeline principal (suspension « plantage systémique ») — même espace de noms que DjDeepAnalysisWorker. */
    private val crashGuard by lazy { DjCrashGuard(context, DjCrashGuard.NAMESPACE_EXTRACTION) }

    /** Incrémenté pour forcer la relecture de l'état de suspension (lecture de préférences, non observable). */
    private val suspensionRefresh = MutableStateFlow(0)

    val progress: StateFlow<DjAnalysisProgress> = combine(
        progressTracker.progress,
        activeIds,
        analyzedRows,
        indexedFromDb,
        suspensionRefresh,
    ) { tracker, active, rows, indexedDb, _ ->
        val counts = DjReadiness.countsOf(active, rows.map { it.songId }, rows.filter { it.usable }.mapTo(HashSet()) { it.songId })
        val running = tracker.isRunning && analysisSupported
        tracker.copy(
            analyzedCount = counts.analyzed,
            skippedCount = counts.skipped,
            librarySize = counts.library,
            indexedCount = indexedDb,
            isReady = DjReadiness.evaluate(counts.analyzed, indexedDb, counts.library).ready,
            // Appareil trop limité : l'analyse ne tourne pas, quoi qu'ait pu rapporter un suivi précédent.
            isRunning = running,
            isWaitingForBackground = running && tracker.isWaitingForBackground,
            isSuspended = analysisSupported && crashGuard.isSuspended(com.fostiva.app.BuildConfig.VERSION_CODE),
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DjAnalysisProgress())

    /**
     * Garde-fou appareil : false = l'analyse IA est désactivée sur ce téléphone (peu de mémoire, risque de ralentissement ou de
     * plantage). La page l'explique (note grisée) et les boutons d'analyse sont désactivés ; le choix de l'utilisateur n'est pas touché.
     */
    val analysisSupported: Boolean by lazy {
        val v = DeviceCapability.verdict(context, DeviceCapability.Feature.DJ_AI_ANALYSIS)
        logger.log(DjLogger.Category.SETTINGS, "[DJ IA] Garde appareil › analyse IA : ${if (v.supported) "autorisée" else "BLOQUÉE"} — ${v.logReason}")
        v.supported
    }

    /** État système réel du worker — texte prêt à afficher, jamais null (fallback explicite). */
    val workManagerStatus: StateFlow<UiText> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(DjDeepAnalysisWorker.WORK_TAG)
            .map { infos -> describe(infos) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiText.res(R.string.settings_dj_worker_unknown))

    // CORRECTIF (voir discussion — "bpm=0.0 pour tous les morceaux") : ShuffleAnalysisWorker
    // n'avait jusqu'ici AUCUNE visibilité côté réglages — impossible de savoir s'il avait ne
    // serait-ce que déjà été planifié. Même mécanisme que workManagerStatus ci-dessus.
    val shuffleWorkManagerStatus: StateFlow<UiText> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ShuffleAnalysisWorker.WORK_TAG)
            .map { infos -> describe(infos) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiText.res(R.string.settings_dj_worker_unknown))

    /** INTERNATIONALISATION : renvoie un [UiText] (résolu par l'écran dans la langue courante). */
    private fun describe(infos: List<WorkInfo>): UiText {
        if (infos.isEmpty()) return UiText.res(R.string.settings_dj_worker_never_scheduled)
        // enqueueUniqueWork avec REPLACE ne garde qu'une tâche active, mais l'historique
        // peut en montrer plusieurs (anciennes, terminées) — on prend la plus récente.
        val info = infos.maxByOrNull { it.generation } ?: infos.first()
        return when (info.state) {
            WorkInfo.State.ENQUEUED  -> UiText.res(R.string.settings_dj_worker_enqueued)
            WorkInfo.State.RUNNING   -> UiText.res(R.string.settings_dj_worker_running)
            WorkInfo.State.SUCCEEDED -> UiText.res(R.string.settings_dj_worker_succeeded)
            WorkInfo.State.FAILED    -> UiText.res(R.string.settings_dj_worker_failed)
            WorkInfo.State.BLOCKED   -> UiText.res(R.string.settings_dj_worker_blocked)
            WorkInfo.State.CANCELLED -> UiText.res(R.string.settings_dj_worker_cancelled)
        }
    }

    /** Option « Analyser pendant la charge » (voir [DjChargingScheduler]). */
    val chargingAnalysis: StateFlow<Boolean> = userPreferences.djChargingAnalysis
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun setChargingAnalysis(enabled: Boolean) {
        if (enabled && !analysisSupported) {
            logger.log(DjLogger.Category.SETTINGS, "[DJ] Analyse pendant la charge : activation refusée — appareil trop limité (garde-fou)")
            return
        }
        logger.log(DjLogger.Category.SETTINGS, "[DJ] Analyse pendant la charge : ${chargingAnalysis.value} → $enabled")
        viewModelScope.launch {
            userPreferences.setDjChargingAnalysis(enabled)
            if (enabled) DjChargingScheduler.ensureScheduled(context, logger)
            else DjChargingScheduler.cancel(context, logger, "désactivée par l'utilisateur")
        }
    }

    val logsDirectoryPath: String get() = logger.logsDirectoryPath()

    /** Réinitialise la personnalisation apprise par le DJ IA (appelé après confirmation dans la page). */
    fun resetPersonalization() {
        logger.log(DjLogger.Category.SETTINGS, "[DJ IA] Réinitialisation de la personnalisation DEMANDÉE par l'utilisateur.")
        viewModelScope.launch {
            runCatching { personalizationEngine.reset() }
                .onSuccess { logger.log(DjLogger.Category.SETTINGS, "[DJ IA] Personnalisation réinitialisée avec succès.") }
                .onFailure { logger.logError(DjLogger.Category.SETTINGS, "[DJ IA] Échec de la réinitialisation de la personnalisation", it) }
        }
    }

    /** Journalise l'ouverture / fermeture de l'encadré « Comment fonctionne le DJ ? » (Préférences › DJ). */
    fun logAboutToggled(opened: Boolean) {
        logger.log(DjLogger.Category.SETTINGS, "[DJ] Encadré « Comment fonctionne le DJ ? » ${if (opened) "déplié" else "replié"}.")
    }

    /**
     * Bouton « Forcer l'analyse maintenant » — relance IMMÉDIATEMENT l'analyse, même au premier plan et même si elle était suspendue.
     *
     * REVUE DE STABILITÉ :
     *  - suspension « plantage systémique » levée ici (action explicite de l'utilisateur) — avant, le worker constatait la suspension
     *    et se terminait en silence : le bouton semblait ne rien faire ;
     *  - anti-rebond ([FORCE_DEBOUNCE_MS]) : chaque appui REMPLACE (annule) l'exécution précédente — trois appuis en 6 s dans les logs ;
     *  - un SEUL travail est relancé : le pipeline principal réalise lui-même l'étape bpm/tonalité (décodage unique) et relance
     *    ShuffleAnalysisWorker pour le reste éventuel à sa fin. Relancer aussi ce dernier (REPLACE) ne faisait qu'ajouter une annulation
     *    inutile et une concurrence sur le premier morceau ;
     *  - l'état complet avant l'appui est journalisé : les logs suffisent à comprendre ce qui s'est passé.
     */
    fun forceAnalysisNow() {
        if (!analysisSupported) {
            logger.log(DjLogger.Category.SETTINGS, "[DJ IA] « Forcer l'analyse maintenant » ignoré — appareil trop limité (garde-fou)")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastForceAtMs < FORCE_DEBOUNCE_MS) {
            logger.log(DjLogger.Category.SETTINGS, "[DJ IA] « Forcer l'analyse maintenant » ignoré — appui répété à ${now - lastForceAtMs}ms (anti-rebond ${FORCE_DEBOUNCE_MS}ms)")
            return
        }
        lastForceAtMs = now
        val p = progress.value
        logger.log(
            DjLogger.Category.SETTINGS,
            "[DJ IA] « Forcer l'analyse maintenant » DEMANDÉ — état avant : bibliothèque=${p.librarySize} analysés=${p.analyzedCount} ignorés=${p.skippedCount} " +
                    "en attente=${(p.librarySize - p.analyzedCount - p.skippedCount).coerceAtLeast(0)} indexés=${p.indexedCount} prêt=${p.isReady} " +
                    "enCours=${p.isRunning} enPause(premier plan)=${p.isWaitingForBackground} suspendue=${p.isSuspended}",
        )
        if (crashGuard.isSuspended(com.fostiva.app.BuildConfig.VERSION_CODE)) {
            crashGuard.clearSuspension()
            suspensionRefresh.value += 1
            logger.log(DjLogger.Category.SETTINGS, "[DJ IA] Suspension (plantage systémique) levée à la demande de l'utilisateur — le disjoncteur reste actif")
        }
        DjDeepAnalysisWorker.enqueueNow(context)
        logger.log(DjLogger.Category.SETTINGS, "[DJ IA] DjDeepAnalysisWorker relancé en mode FORCÉ (REPLACE) — bpm/tonalité intégrés au pipeline, ShuffleAnalysisWorker relancé par lui à sa fin pour le reste éventuel")
    }

    @Volatile
    private var lastForceAtMs = 0L

    private companion object {
        /** Délai minimal entre deux « Forcer l'analyse » (chaque appui remplace l'exécution en cours). */
        const val FORCE_DEBOUNCE_MS = 3_000L
    }
}