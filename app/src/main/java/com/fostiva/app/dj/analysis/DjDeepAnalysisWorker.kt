package com.fostiva.app.dj.analysis

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.model.SongFeatures
import com.fostiva.app.data.repository.SongFeaturesRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.data.dao.DjAnalyzedRow
import com.fostiva.app.dj.data.entity.DjSongFeaturesEntity
import com.fostiva.app.dj.data.repository.DjFeaturesRepository
import com.fostiva.app.dj.data.repository.DjGraphRepository
import com.fostiva.app.dj.index.ClusterBuilder
import com.fostiva.app.dj.index.KnnGraphBuilder
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.dj.util.DjProgressTracker
import com.fostiva.app.util.AppForegroundTracker
import com.fostiva.app.shuffle.ShuffleAnalysisWorker
import com.google.gson.Gson
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import timber.log.Timber

/**
 * Fostiva — DJ IA v3 : worker d'analyse profonde ("Analyse 2", voir PLAN_DJ_AI_Fostiva.md §4).
 *
 * CORRECTIF DEFINITIF (voir discussion — echecs repetes de @HiltWorker) : constructeur
 * standard (Context, WorkerParameters), dependances resolues manuellement via
 * DjWorkerEntryPoint (EntryPointAccessors) — voir bloc `by lazy` ci-dessous.
 *
 * CORRECTIF (voir discussion — "le worker s'auto-annule en boucle") : DEUX façons
 * de planifier ce worker, avec des politiques DIFFÉRENTES et volontairement
 * distinctes :
 *   - [enqueueNow] (REPLACE) : réservé aux déclenchements EXPLICITES de
 *     l'utilisateur (bouton "Forcer l'analyse maintenant") et à l'auto-relance
 *     interne en fin de lot (où, par construction, rien ne tourne déjà — REPLACE
 *     n'y annule donc jamais un travail en cours).
 *   - [enqueueIfNotRunning] (KEEP) : à utiliser pour TOUS les déclenchements
 *     automatiques/passifs (ex. MainActivity.onStart(), qui se déclenche à
 *     chaque retour au premier plan de l'app — verrouillage d'écran, changement
 *     d'appli, etc., pas seulement le tout premier lancement). Utiliser REPLACE
 *     à ces endroits-là annulait le travail en cours à chaque fois que
 *     l'utilisateur touchait simplement son téléphone pendant l'analyse d'un
 *     morceau (~45-60s), empêchant toute progression réelle.
 *
 * CORRECTIF PERFORMANCE (voir discussion — décodage dupliqué) : l'audio n'est
 * décodé qu'UNE SEULE FOIS par morceau (voir [analyzeOneSong]) et partagé entre
 * [BeatGridExtractor] et [StructureSegmenter] — élimine un décodage complet par
 * morceau, sans aucune perte de qualité (même PCM, juste réutilisé). L'extraction
 * d'embeddings (EffNet/MusicNN, taux d'échantillonnage différent) garde son
 * propre décodage indépendant.
 *
 * CORRECTIF (vitesse — voir discussion du 26/08) : setExpedited() conservé — voir
 * ShuffleAnalysisWorker pour le détail complet. getForegroundInfo()/setForeground()
 * SUPPRIMÉS depuis (voir discussion du 29/08 — "ça crash à chaque lancement") : dès que
 * cette promotion a fini par réussir de façon fiable, l'app s'est mise à planter
 * systématiquement au démarrage. Voir la note détaillée dans ShuffleAnalysisWorker.
 *
 * REVUE DE STABILITÉ (avant première publication — « Forcer l'analyse » doit TOUJOURS faire ce qu'il annonce) :
 *   1. Un lancement FORCÉ lève la suspension « plantage systémique » (avant : le worker constatait la suspension et se
 *      terminait en silence → le bouton ne faisait rien). Le disjoncteur reste actif pour la suite.
 *   2. Une ANNULATION (arrêt système, ou remplacement par un nouveau lancement forcé) n'est plus avalée par `catch (Throwable)` :
 *      elle est relancée, journalisée comme telle (≠ échec) et n'écrase plus l'état de l'exécution qui la remplace.
 *   3. La location du pipeline est rattachée à l'exécution (jeton — voir [AnalysisPipeline.beginDeepRun]).
 *   4. Compteurs : source unique [DjReadiness.countsOf] (actifs / analysés utilisables / ignorés / en attente) ; lignes orphelines
 *      (morceaux supprimés) purgées ; un morceau en échec ne provoque plus de relance sans fin ; contrôle de cohérence journalisé
 *      à la fin de chaque lot.
 *   5. L'état « en pause : application au premier plan » est publié ([DjAnalysisProgress.isWaitingForBackground]).
 *
 * AJOUT (analyse pendant la charge — voir [DjChargingScheduler]) : tant qu'il reste des morceaux, ce worker (re)planifie la tâche
 * périodique déclenchée par le système en charge (et l'annule quand tout est analysé). En « mode discret » (chargeur branché et
 * écran éteint) il ne publie ni notification de progression ni annonce « DJ prêt » (reportée, jamais perdue : l'indicateur
 * « déjà annoncé » n'est pas posé).
 */
class DjDeepAnalysisWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    companion object {
        const val WORK_TAG = "dj_deep_analysis"
        const val KEY_ANALYZED_COUNT = "dj_analyzed_count"
        const val KEY_TOTAL_REMAINING = "dj_total_remaining"
        /** true = lancement EXPLICITE de l'utilisateur (« Forcer l'analyse ») : travaille même au premier plan. */
        const val KEY_FORCED = "forced"
        private const val BATCH_SIZE_PER_RUN = 600 // limite raisonnable par exécution
        // CORRECTIF (disponibilité — voir discussion du 26/08, log log-20260826_225641) :
        // voir note d'appel dans runAnalysis(). Cadence de reconstruction périodique de
        // l'index PENDANT une exécution longue.
        // CORRECTIF (voir log-20261101_102630 : 115 analyses, 2 reconstructions seulement ; 255 analyses sans aucune) :
        // l'ancien déclencheur « tous les 25 morceaux de CETTE session » ne servait à rien — la session (doWork) est
        // coupée dès que l'utilisateur ouvre l'appli (60 annulations dans les logs), son compteur repartait à zéro, et une
        // session annulée ne reconstruisait jamais. Le compteur est maintenant PERSISTANT (nombre de morceaux analysés
        // lors de la dernière reconstruction réussie) et le pas est proportionnel à la bibliothèque : une reconstruction
        // complète coûte de plus en plus cher (~22 s à 400 morceaux, plusieurs minutes à ~2 800).
        private const val INDEX_REBUILD_MIN_STEP = 100
        private const val INDEX_REBUILD_STEP_RATIO = 0.10f
        /** Reconstruction de fin de lot : seulement si au moins ce nombre de morceaux n'est pas encore dans l'index. */
        private const val INDEX_REBUILD_MIN_AT_BATCH_END = 25
        /** En dessous de ce nombre de morceaux analysés (utilisables), aucune reconstruction d'index (graphe non significatif). */
        private const val INDEX_REBUILD_MIN_ANALYZED = 20
        private const val INDEX_PREFS = "dj_index_state"
        private const val KEY_LAST_REBUILD_ANALYZED = "last_rebuild_analyzed"
        // CORRECTIF (voir discussion — "Last Last" / DjCrashGuard) : valeur impossible à
        // obtenir par un calcul normal (toujours dans [0,1]) — marque un morceau mis à
        // l'écart définitivement après avoir fait planter le processus. Voir
        // DjSongFeaturesDao.getSongIdsWithMissingBeatGrid, qui l'exclut explicitement.
        private const val POISON_BEAT_GRID_CONFIDENCE = -1f

        fun buildRequest(forced: Boolean = false): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<DjDeepAnalysisWorker>()
                .addTag(WORK_TAG)
                .setInputData(workDataOf(KEY_FORCED to forced))
                // CORRECTIF (vitesse) : voir note équivalente sur ShuffleAnalysisWorker.
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()

        /**
         * RÉSERVÉ aux déclenchements explicites (bouton "Forcer l'analyse") et à
         * l'auto-relance interne en fin de lot. Voir note de classe — NE PAS
         * utiliser depuis un point d'entrée automatique/passif (onStart, etc.),
         * ça annule tout travail en cours à chaque appel.
         */
        fun enqueueNow(context: Context, forced: Boolean = true) {
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_TAG, ExistingWorkPolicy.REPLACE, buildRequest(forced))
        }

        /**
         * À utiliser pour TOUS les déclenchements automatiques/passifs (voir
         * MainActivity). KEEP : si une exécution est déjà en cours ou en attente,
         * on la laisse continuer telle quelle — ne l'annule jamais.
         */
        fun enqueueIfNotRunning(context: Context) {
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_TAG, ExistingWorkPolicy.KEEP, buildRequest())
        }
    }

    // ── Dépendances résolues manuellement via Hilt EntryPoint (voir note de classe) ──
    private val entryPoint: DjWorkerEntryPoint by lazy {
        EntryPointAccessors.fromApplication(applicationContext, DjWorkerEntryPoint::class.java)
    }
    private val songRepository get() = entryPoint.songRepository()
    private val songFeaturesRepository get() = entryPoint.songFeaturesRepository()
    private val embeddingExtractor get() = entryPoint.embeddingExtractor()
    private val djFeaturesRepository get() = entryPoint.djFeaturesRepository()
    private val djGraphRepository get() = entryPoint.djGraphRepository()
    private val beatGridExtractor get() = entryPoint.beatGridExtractor()
    private val structureSegmenter get() = entryPoint.structureSegmenter()
    private val pretrainedHeadsExtractor get() = entryPoint.pretrainedHeadsExtractor()
    private val clusterBuilder get() = entryPoint.clusterBuilder()
    private val knnGraphBuilder get() = entryPoint.knnGraphBuilder()
    private val readinessNotifier get() = entryPoint.readinessNotifier()
    private val progressTracker get() = entryPoint.progressTracker()
    private val logger get() = entryPoint.logger()
    private val audioFeatureExtractor get() = entryPoint.audioFeatureExtractor()
    private val smartShuffleEngine get() = entryPoint.smartShuffleEngine()

    private val gson = Gson()
    // CORRECTIF (voir discussion — "Last Last" fait planter le processus entier de façon
    // reproductible) : voir DjCrashGuard pour le détail du mécanisme.
    private val crashGuard by lazy { com.fostiva.app.dj.util.DjCrashGuard(applicationContext, com.fostiva.app.dj.util.DjCrashGuard.NAMESPACE_EXTRACTION) }

    /** true si ce doWork() a programmé son propre successeur (auto-relance) : la location du pipeline est alors conservée. */
    private var relaunched = false

    /** Jeton de CETTE exécution (voir [AnalysisPipeline.beginDeepRun]) : seule l'exécution propriétaire renouvelle/rend la location. */
    private var runToken = 0L

    /** Lignes orphelines (morceaux supprimés de la bibliothèque) retirées de dj_song_features au démarrage de cette exécution. */
    private var orphansPurged = 0

    /** Résultat d'analyse d'un morceau (voir [analyzeOneSong]). */
    private enum class Outcome {
        /** Ligne écrite avec un embedding exploitable : le morceau compte comme « analysé ». */
        USABLE,
        /** Ligne écrite SANS embedding : traité (jamais relancé en boucle) mais inutilisable → compté « ignoré ». */
        UNUSABLE,
        /** Le morceau a disparu de la base entre-temps : rien écrit. */
        SONG_GONE,
    }

    /** Nombre de morceaux dont l'étape bpm/tonalité a été faite ICI (pipeline intégré) pendant cette session. */
    private var shuffleStepsDone = 0

    override suspend fun doWork(): Result = try {
        runToken = AnalysisPipeline.beginDeepRun()
        runAnalysis()
    } catch (e: CancellationException) {
        // CORRECTIF (revue de stabilité — 314 « ÉCHEC GLOBAL … Job was cancelled » dans les logs) : l'annulation est NORMALE (arrêt
        // système, ou « Forcer l'analyse » qui remplace l'exécution en cours). Elle était avalée par le `catch (Throwable)` ci-dessous,
        // journalisée comme un échec et surtout elle remettait isRunning=false APRÈS le démarrage de l'exécution remplaçante.
        logger.log(
            DjLogger.Category.EXTRACTION,
            "Exécution ARRÊTÉE (${e.message}) — arrêt système ou remplacement par un lancement forcé : ce n'est PAS un échec, " +
                    "les morceaux non terminés seront repris",
        )
        if (AnalysisPipeline.isDeepRunCurrent(runToken)) {
            progressTracker.update { it.copy(isRunning = false, isWaitingForBackground = false) }
        }
        throw e
    } catch (e: Throwable) {
        logger.log(DjLogger.Category.EXTRACTION, "ÉCHEC GLOBAL doWork() — ${e::class.simpleName}: ${e.message}")
        Timber.e(e, "DjDeepAnalysisWorker : échec global")
        if (AnalysisPipeline.isDeepRunCurrent(runToken)) {
            progressTracker.update { it.copy(isRunning = false, isWaitingForBackground = false) }
        }
        Result.failure()
    } finally {
        // Passage de relais (voir AnalysisPipeline) : tant que ce worker travaille il possède le pipeline, et
        // ShuffleAnalysisWorker s'efface. Dès qu'il s'arrête (fin, échec ou arrêt système) sans successeur, la location
        // est rendue et ShuffleAnalysisWorker est relancé pour finir ce qui resterait (ex. morceaux déjà analysés ici).
        // CORRECTIF : si une exécution PLUS RÉCENTE a pris le relais (REPLACE), la location lui appartient — on n'y touche pas.
        if (!relaunched) {
            if (AnalysisPipeline.endDeepRun(runToken)) {
                try {
                    ShuffleAnalysisWorker.enqueueIfNotRunning(applicationContext)
                    logger.log(DjLogger.Category.EXTRACTION, "Pipeline principal terminé/arrêté — ShuffleAnalysisWorker relancé pour le reste éventuel (KEEP)")
                } catch (e: Exception) {
                    logger.log(DjLogger.Category.EXTRACTION, "Relance de ShuffleAnalysisWorker impossible — ${e::class.simpleName}: ${e.message}")
                }
            } else {
                logger.log(
                    DjLogger.Category.EXTRACTION,
                    "Fin de cette exécution : une exécution plus récente a pris le relais (REPLACE) — location et relance de " +
                            "ShuffleAnalysisWorker laissées à celle-ci",
                )
            }
        }
    }

    /**
     * L'analyse ne travaille QUE lorsque l'application est en arrière-plan (voir AppForegroundTracker) :
     * embeddings, décodage et segmentation monopolisent plusieurs cœurs et faisaient ramer l'interface,
     * les stats et la lecture. Suspendu (aucun calcul) tant que l'application est visible ; sans effet
     * pour un lancement forcé (bouton « Forcer l'analyse »).
     */
    private suspend fun waitForBackground(where: String) {
        if (inputData.getBoolean(KEY_FORCED, false)) return
        if (!AppForegroundTracker.isForeground.value) return
        val since = System.currentTimeMillis()
        logger.log(DjLogger.Category.EXTRACTION, "PAUSE ($where) : application au premier plan — analyse suspendue jusqu'au retour en arrière-plan")
        // CORRECTIF : l'écran Préférences › DJ IA annonçait « Analyse en cours… » (bouton bloqué) alors que rien ne progressait.
        progressTracker.update { it.copy(isWaitingForBackground = true) }
        try {
            AppForegroundTracker.awaitBackground()
        } finally {
            progressTracker.update { it.copy(isWaitingForBackground = false) }
        }
        AnalysisPipeline.renewDeepLease(runToken)
        logger.log(
            DjLogger.Category.EXTRACTION,
            "REPRISE ($where) : application en arrière-plan — pause de ${(System.currentTimeMillis() - since) / 1000}s",
        )
    }

    /**
     * Point de contrôle entre deux étapes lourdes d'un morceau : annulation (le système arrête le worker → on sort
     * dans la seconde, au lieu de finir le morceau et de se faire tuer en plein calcul), retour de l'utilisateur au
     * premier plan, et « zone sacrée » F-Mix (le CPU doit rester libre pour la lecture).
     */
    private suspend fun checkpoint(where: String) {
        currentCoroutineContext().ensureActive()
        waitForBackground(where)
        val coolWait = com.fostiva.app.dj.transition.MixLoadGate.awaitCool(stopped = { isStopped })
        if (coolWait > 0L) logger.log(DjLogger.Category.EXTRACTION, "analyse en pause ${coolWait}ms (zone sacrée F-Mix) — $where")
        currentCoroutineContext().ensureActive()
    }

    private suspend fun runAnalysis(): Result {
        val forcedRun = inputData.getBoolean(KEY_FORCED, false)
        // GARDE-FOU APPAREIL : sur un téléphone trop limité (mode « RAM faible », mémoire d'application minuscule), charger les modèles
        // d'IA et décoder l'audio en continu risque de le ralentir ou de le faire planter. L'analyse IA n'est alors pas lancée ;
        // le choix de l'utilisateur n'est pas modifié et Préférences › DJ IA l'explique.
        val capability = com.fostiva.app.util.DeviceCapability.verdict(applicationContext, com.fostiva.app.util.DeviceCapability.Feature.DJ_AI_ANALYSIS)
        if (!capability.supported) {
            logger.log(DjLogger.Category.EXTRACTION, "GARDE APPAREIL : analyse IA NON lancée — ${capability.logReason}")
            progressTracker.update { it.copy(isRunning = false) }
            return Result.success()
        }
        logger.log(
            DjLogger.Category.EXTRACTION,
            "=== doWork() démarré (runAttemptCount=$runAttemptCount, forcé=$forcedRun, " +
                    "premierPlan=${AppForegroundTracker.isForeground.value}) ===",
        )
        // Disjoncteur (voir DjCrashGuard) : analyse suspendue après un plantage SYSTÉMIQUE → ni relance, ni tentative, ni batterie.
        if (crashGuard.isSuspended(com.fostiva.app.BuildConfig.VERSION_CODE)) {
            if (forcedRun) {
                // CORRECTIF (revue de stabilité) : « Forcer l'analyse » = demande EXPLICITE de l'utilisateur. Avant, ce cas se terminait en
                // silence (Result.success, rien d'analysé, aucun message) — le bouton semblait cassé.
                logger.log(
                    DjLogger.Category.EXTRACTION,
                    "🔓 Suspension (plantage systémique) LEVÉE par le lancement forcé — action explicite de l'utilisateur. " +
                            "Le disjoncteur reste actif : l'analyse sera de nouveau suspendue si elle replante plusieurs fois d'affilée.",
                )
                crashGuard.clearSuspension()
                progressTracker.update { it.copy(isSuspended = false) }
            } else {
                logger.log(DjLogger.Category.EXTRACTION, "⛔ Analyse SUSPENDUE (plantage systémique détecté plus tôt) — reprise : à la prochaine version de l'application, dans 24 h au plus, ou immédiatement via « Forcer l'analyse maintenant »")
                DjChargingScheduler.cancel(applicationContext, logger, "analyse suspendue après plantage systémique")
                progressTracker.update { it.copy(isRunning = false, isSuspended = true) }
                return Result.success()
            }
        }
        // AVANT tout travail (requêtes de démarrage, réparation, reconstruction d'index) : au premier plan, on attend.
        waitForBackground("démarrage")
        progressTracker.update { it.copy(isRunning = true, isSuspended = false) }

        // CORRECTIF (voir discussion — "Last Last" (songId=800) fait planter le processus
        // entier de façon reproductible à chaque lancement, toujours au même endroit —
        // mel-spectrogram/inférence, juste après le décodage. Aucune exception Kotlin
        // catchable n'est jamais levée : signature typique d'un crash NATIF (MediaCodec ou
        // TFLite/ONNX côté JNI), qui tue le processus avant que le moindre bloc catch
        // Kotlin ait une chance de s'exécuter. Voir DjCrashGuard pour le mécanisme complet.
        // Sans ce garde-fou, l'app crashait à l'identique à CHAQUE lancement, indéfiniment,
        // toujours sur le même morceau — plus aucune progression possible.
        if (crashGuard.hasPendingFromThisProcess()) {
            logger.log(
                DjLogger.Category.EXTRACTION,
                "Marque « en cours » laissée par une instance précédente de CE processus (redémarrage du worker) — " +
                        "pas un crash, aucun morceau mis à l'écart.",
            )
        }
        crashGuard.peekPendingCrash()?.let { poisonSongId ->
            // CORRECTIF (voir DjCrashGuard.judgePendingCrash) : une mort du processus n'est plus automatiquement la faute
            // du morceau — la raison fournie par le système décide (plantage natif → écarté ; arrêt extérieur → repris ;
            // cas incertain → écarté seulement au 2e échec consécutif).
            val verdict = crashGuard.judgePendingCrash(poisonSongId)
            val poisonTitle = songRepository.findById(poisonSongId)?.title
            logger.log(
                DjLogger.Category.EXTRACTION,
                "Processus précédent mort pendant l'analyse de songId=$poisonSongId '$poisonTitle' — raison système : " +
                        "${verdict.exitDescription} — décision : ${verdict.explanation}",
            )
            if (verdict.blacklist) {
                val streak = crashGuard.registerCrashVerdict(poisonSongId)
                if (crashGuard.isSystemic(streak)) {
                    // $streak morceaux DIFFÉRENTS ont planté d'affilée sans qu'aucun ne réussisse : ce n'est pas un fichier, c'est le code
                    // (ex. bibliothèque native mal chargée en release). On ne condamne plus personne et on arrête de boucler.
                    logger.log(
                        DjLogger.Category.EXTRACTION,
                        "⛔ PLANTAGE SYSTÉMIQUE : $streak morceaux différents d'affilée (dernier : songId=$poisonSongId '$poisonTitle') sans aucun succès " +
                                "entre eux → AUCUNE mise à l'écart, analyse SUSPENDUE (reprise à la prochaine version de l'appli, 24 h au plus). " +
                                "Cause à chercher dans le code natif (TFLite / ONNX Runtime / décodeur), pas dans les fichiers audio.",
                    )
                    crashGuard.suspendAnalysis(com.fostiva.app.BuildConfig.VERSION_CODE)
                    crashGuard.clearPending()
                    DjChargingScheduler.cancel(applicationContext, logger, "plantage systémique")
                    progressTracker.update { it.copy(isRunning = false, isSuspended = true) }
                    return Result.success()
                }
                handlePoisonedSong(poisonSongId)
            }
            // Effacé seulement APRÈS un traitement complet et réussi — voir DjCrashGuard
            // et handlePoisonedSong() pour le détail de pourquoi l'ancien ordre bouclait.
            crashGuard.clearPending()
        }

        // CORRECTIF (vitesse — voir note sur SongDao.getAllSongsByPriority) : ordre de
        // priorité PARTAGÉ avec ShuffleAnalysisWorker (récemment joué, puis récemment
        // ajouté, puis id croissant) au lieu de l'ordre alphabétique artiste/album
        // d'observeAllSongs(). Les deux workers convergent maintenant sur les mêmes
        // morceaux à peu près en même temps, et le DJ IA devient utilisable plus vite sur
        // ce que l'utilisateur écoute réellement.
        val allSongs = songRepository.getAllSongsByPriority()
        // REVUE DE STABILITÉ — compteurs : voir DjReadiness.countsOf (source unique). Les lignes de morceaux SUPPRIMÉS de la bibliothèque
        // sont d'abord purgées (elles gonflaient « déjà analysés » : 3 684 + 3 624 à analyser = 7 308 pour une bibliothèque de 7 303).
        val activeIds: Set<Long> = allSongs.mapTo(HashSet(allSongs.size)) { it.id }
        val featureRows = purgeOrphanRows(djFeaturesRepository.getAnalyzedRows())
        val analyzedIds: Set<Long> = featureRows.mapTo(HashSet(featureRows.size)) { it.songId }   // TRAITÉS (utilisables ou non)
        val usableIds: Set<Long> = featureRows.filter { it.usable }.mapTo(HashSet()) { it.songId }
        val startCounts = DjReadiness.countsOf(activeIds, analyzedIds, usableIds)
        /** Morceaux ANALYSÉS = utilisables (base des seuils « DJ prêt » et de l'index). */
        val analyzedAtStart = startCounts.analyzed
        logger.log(DjLogger.Category.EXTRACTION, "Décompte de départ : ${startCounts.logLine()} (lignes orphelines purgées=$orphansPurged)")
        val remaining = allSongs.filter { it.id !in analyzedIds }
        // Analyse pendant la charge : relance automatique par le système tant qu'il reste à faire, arrêt une fois tout analysé.
        try {
            if (remaining.any { !it.isMissing }) {
                if (entryPoint.userPreferences().djChargingAnalysis.first()) DjChargingScheduler.ensureScheduled(applicationContext, logger)
            } else {
                DjChargingScheduler.cancel(applicationContext, logger, "rien à analyser")
            }
        } catch (e: Exception) {
            logger.log(DjLogger.Category.EXTRACTION, "[Charge] planification impossible — ${e::class.simpleName}: ${e.message}")
        }
        progressTracker.update { it.copy(analyzedCount = analyzedAtStart, skippedCount = startCounts.skipped, librarySize = allSongs.size) }

        // CORRECTIF (voir discussion — "bpm=0.0 pour tous les morceaux") : un morceau déjà
        // présent dans dj_song_features n'est JAMAIS retouché par la boucle principale
        // ci-dessous (filtre "remaining" au-dessus). Si son bpm a été enregistré à 0 (parce
        // que ShuffleAnalysisWorker n'était pas encore passé, ou pas encore triggé au bon
        // moment — voir bug n°1 sur ShuffleAnalysisWorker), il restait bloqué à 0 pour
        // toujours, même une fois song_features correctement rempli. Cette passe répare ces
        // entrées SANS refaire tout le travail IA déjà fait (embeddings/structure/têtes) —
        // seule la grille de battements est recalculée.
        repairStaleBeatGrids()

        // CORRECTIF (disponibilité — voir discussion du 26/08, log log-20260826_225641) :
        // rattrape immédiatement un index resté à "0 morceau indexé" alors que des
        // centaines de morceaux sont déjà analysés (dj_song_features) — situation exacte
        // rencontrée après les correctifs de vitesse : le worker ne se faisant (presque)
        // plus interrompre, il pouvait tourner des heures sans jamais atteindre le point
        // de reconstruction habituel (fin de lot, voir INDEX_REBUILD_INTERVAL plus bas).
        // Sans ce rattrapage, il aurait fallu attendre le premier multiple de
        // INDEX_REBUILD_INTERVAL morceaux nouvellement analysés dans CETTE session avant
        // que le DJ IA devienne testable.
        val libraryForIndex = allSongs.count { !it.isMissing }
        val indexedCountAtStart = djGraphRepository.indexedSongCount()
        val sinceRebuildAtStart = analyzedAtStart - lastRebuildAnalyzed()
        logger.log(
            DjLogger.Category.INDEX,
            "Politique d'index au démarrage : analysés=${analyzedAtStart} indexés=$indexedCountAtStart " +
                    "dernière reconstruction à ${lastRebuildAnalyzed()} analysés (+$sinceRebuildAtStart depuis, pas=${rebuildStep(analyzedAtStart)})",
        )
        if (analyzedAtStart >= DjModelConstants.MIN_ANALYZED_SONGS_FOR_READY) {
            val startReason = when {
                orphansPurged > 0 -> "$orphansPurged ligne(s) de morceaux supprimés retirée(s) de dj_song_features : l'index peut encore les référencer"
                indexedCountAtStart == 0 -> "index vide malgré ${analyzedAtStart} morceaux déjà analysés"
                sinceRebuildAtStart >= rebuildStep(analyzedAtStart) ->
                    "+$sinceRebuildAtStart morceaux analysés depuis la dernière reconstruction (sessions précédentes interrompues)"
                else -> null
            }
            if (startReason != null) {
                logger.log(DjLogger.Category.INDEX, "Reconstruction de rattrapage au démarrage — $startReason")
                maybeRebuildIndexAndNotify(force = true, analyzedForState = analyzedAtStart)
            }
        }

        if (remaining.isEmpty()) {
            logger.log(DjLogger.Category.EXTRACTION, "Rien à analyser — bibliothèque=${allSongs.size} déjà analysés=${analyzedAtStart}")
            // Tout est analysé : synchronisation FINALE de l'index si des morceaux n'y sont pas encore passés
            // (CORRECTIF log-20261029_224213 : l'index restait figé à 810/853 indéfiniment, force=false).
            val requiredIndexedNow = DjReadiness.requiredIndexed(libraryForIndex)
            val indexedNow = djGraphRepository.indexedSongCount()
            val sinceNow = analyzedAtStart - lastRebuildAnalyzed()
            val finalSync = analyzedAtStart >= DjModelConstants.MIN_ANALYZED_SONGS_FOR_READY && sinceNow > 0
            if (finalSync) {
                logger.log(
                    DjLogger.Category.INDEX,
                    "Analyse terminée — synchronisation finale de l'index (+$sinceNow morceaux hors index ; indexés=$indexedNow requis=$requiredIndexedNow)",
                )
            } else if (indexedNow < requiredIndexedNow) {
                logger.log(
                    DjLogger.Category.INDEX,
                    "Index sous le seuil requis (indexés=$indexedNow requis=$requiredIndexedNow) mais aucune donnée nouvelle depuis la dernière " +
                            "reconstruction : inutile de relancer (mêmes entrées, même résultat) — vérifier les morceaux écartés dans les logs INDEX",
                )
            }
            maybeRebuildIndexAndNotify(force = finalSync, analyzedForState = analyzedAtStart)
            progressTracker.update { it.copy(isRunning = false) }
            // Tout est analysé : plus rien à suivre, on retire la notification de progression (sinon elle restait affichée).
            readinessNotifier.cancelProgress("rien à analyser (${allSongs.size} morceaux, ${analyzedAtStart} déjà analysés)")
            return Result.success(workDataOf(KEY_ANALYZED_COUNT to 0, KEY_TOTAL_REMAINING to 0))
        }
        logger.log(
            DjLogger.Category.EXTRACTION,
            "${remaining.size} pistes à analyser (bibliothèque totale=${allSongs.size}, déjà analysés=${analyzedAtStart})",
        )

        // Décompte de la session : analysés = utilisables ; ignorés = traités mais inutilisables ; échecs = rien d'écrit (morceau
        // retenté au prochain démarrage, JAMAIS en boucle dans cette chaîne de lots — voir stillRemaining).
        var analyzedInSession = 0
        var skippedInSession = 0
        var failedInSession = 0
        var thresholdRebuildTried = false
        val batch = remaining.take(remaining.size.coerceAtMost(BATCH_SIZE_PER_RUN))

        for (song in batch) {
            if (isStopped) {
                logger.log(DjLogger.Category.EXTRACTION, "Worker arrêté par le système après $analyzedInSession morceaux")
                break
            }
            // Attente arrière-plan + « zone sacrée » F-Mix (le CPU doit rester libre pour la lecture) + annulation.
            checkpoint("avant songId=${song.id}")
            AnalysisPipeline.renewDeepLease(runToken)
            if (isStopped) break
            val songStart = System.currentTimeMillis()
            // CORRECTIF (voir discussion — "Last Last" / DjCrashGuard) : marque ce morceau
            // comme "en cours" AVANT l'opération risquée, effacée dans le `finally`
            // ci-dessous quel que soit le dénouement (succès, échec géré, annulation). Si le
            // processus meurt brutalement pendant analyzeOneSong() (crash natif), cette
            // marque ne sera PAS effacée et restera lisible au prochain lancement.
            try {
                // CRÉNEAU EXCLUSIF (voir AnalysisPipeline) : jamais deux analyses/reconstructions en même temps. La marque
                // « en cours » n'est posée qu'une fois le créneau obtenu (l'attente ne compte pas comme risque).
                val outcome = AnalysisPipeline.exclusive(
                    owner = "DEEP songId=${song.id}",
                    onContended = { waited, heldBy ->
                        logger.log(DjLogger.Category.EXTRACTION, "attente du créneau d'analyse ${waited}ms (occupé par $heldBy) avant songId=${song.id}")
                    },
                ) {
                    crashGuard.markPending(song.id)
                    analyzeOneSong(song.id, song.filePath, song.durationMs)
                }
                crashGuard.clearStrikes(song.id)
                crashGuard.noteSongCompleted()   // un succès : la série de plantages éventuelle repart à zéro
                when (outcome) {
                    Outcome.USABLE -> {
                        analyzedInSession++
                        logger.log(
                            DjLogger.Category.EXTRACTION,
                            "OK songId=${song.id} '${song.title}' (${song.durationMs}ms) — analysé en ${System.currentTimeMillis() - songStart}ms",
                        )
                    }
                    Outcome.UNUSABLE -> {
                        skippedInSession++
                        logger.log(
                            DjLogger.Category.EXTRACTION,
                            "IGNORÉ songId=${song.id} '${song.title}' (${song.durationMs}ms) — traité en ${System.currentTimeMillis() - songStart}ms mais SANS embedding exploitable : " +
                                    "compté « ignoré », jamais relancé en boucle, inutilisable par le DJ",
                        )
                    }
                    Outcome.SONG_GONE -> {
                        failedInSession++
                        logger.log(
                            DjLogger.Category.EXTRACTION,
                            "ABANDON songId=${song.id} '${song.filePath}' — le morceau a disparu de la base pendant l'analyse (rien d'écrit)",
                        )
                    }
                }
            } catch (e: CancellationException) {
                // CORRECTIF (cohérence avec ShuffleAnalysisWorker — voir sa note du 26/08) :
                // ne jamais avaler une annulation de coroutine. analyzeOneSong() n'écrit son
                // UPSERT qu'à la toute fin, donc ce cas ne corrompait rien ici — mais le
                // pattern correct est de toujours la relancer, pas de la traiter comme un
                // échec ordinaire (décodage, IO, etc. ci-dessous).
                logger.log(DjLogger.Category.EXTRACTION, "ANNULATION songId=${song.id} — worker arrêté par le système, morceau repris au prochain lancement")
                throw e
            } catch (e: Exception) {
                failedInSession++
                logger.log(DjLogger.Category.EXTRACTION, "ÉCHEC songId=${song.id} '${song.filePath}' — ${e::class.simpleName}: ${e.message} (rien d'écrit — retenté au prochain démarrage, pas dans cette chaîne de lots)")
                Timber.w(e, "DjDeepAnalysisWorker : échec pour ${song.filePath}")
                crashGuard.clearStrikes(song.id) // échec GÉRÉ : le processus a survécu, ce n'est pas un plantage du morceau
                crashGuard.noteSongCompleted()
            } finally {
                // Atteint dans tous les cas SAUF crash natif (process tué avant d'y arriver)
                // — c'est précisément ce qu'on veut détecter. N'efface que SA marque (voir DjCrashGuard).
                crashGuard.clearPending(song.id)
            }
            if ((analyzedInSession + skippedInSession + failedInSession) % 3 == 0) {
                setProgress(workDataOf(KEY_ANALYZED_COUNT to analyzedInSession, KEY_TOTAL_REMAINING to remaining.size))
                // La notification compte les morceaux TRAITÉS (utilisables + ignorés) : même définition que « restants » = sans ligne.
                updateProgressNotification(analyzedInSession + skippedInSession, remaining.size, allSongs.size)
                progressTracker.update {
                    it.copy(
                        analyzedCount = analyzedAtStart + analyzedInSession,
                        skippedCount = startCounts.skipped + skippedInSession,
                        librarySize = allSongs.size,
                    )
                }
            }
            // Reconstruction de l'index : voir INDEX_REBUILD_* (pas proportionnel, compteur persistant) et le seuil
            // « DJ IA prêt » (franchi → reconstruction immédiate pour que le DJ devienne activable tout de suite).
            val analyzedNow = analyzedAtStart + analyzedInSession
            // CORRECTIF : l'ancien test `==` ratait le franchissement si le compteur sautait le seuil. `>=` + « jamais reconstruit à ce
            // niveau » (+ une seule tentative par exécution, pour ne pas retenter après chaque morceau si la reconstruction échoue).
            val requiredNow = DjReadiness.requiredAnalyzed(allSongs.size)
            val crossedReadyThreshold = !thresholdRebuildTried && analyzedNow >= requiredNow && lastRebuildAnalyzed() < requiredNow
            val sinceRebuild = analyzedNow - lastRebuildAnalyzed()
            val periodicReason = when {
                crossedReadyThreshold -> "seuil de disponibilité du DJ IA franchi ($analyzedNow morceaux analysés)"
                sinceRebuild >= rebuildStep(analyzedNow) -> "+$sinceRebuild morceaux analysés depuis la dernière reconstruction (pas=${rebuildStep(analyzedNow)})"
                else -> null
            }
            if (periodicReason != null && !isStopped) {
                if (crossedReadyThreshold) thresholdRebuildTried = true
                logger.log(DjLogger.Category.INDEX, "Reconstruction périodique de l'index — $periodicReason")
                maybeRebuildIndexAndNotify(force = true, analyzedForState = analyzedNow)
            }
        }

        logger.log(
            DjLogger.Category.EXTRACTION,
            "=== Lot terminé — $analyzedInSession analysés, $skippedInSession ignorés (sans embedding), $failedInSession échecs sur ${batch.size} tentés ===",
        )
        verifyCounts(expectedAnalyzed = analyzedAtStart + analyzedInSession, expectedSkipped = startCounts.skipped + skippedInSession)
        val analyzedAtEnd = analyzedAtStart + analyzedInSession
        val sinceAtEnd = analyzedAtEnd - lastRebuildAnalyzed()
        val endRebuild = !isStopped && sinceAtEnd >= INDEX_REBUILD_MIN_AT_BATCH_END
        logger.log(
            DjLogger.Category.INDEX,
            "Fin de lot : analysés=$analyzedAtEnd, +$sinceAtEnd depuis la dernière reconstruction → " +
                    if (endRebuild) "reconstruction de fin de lot" else if (isStopped) "worker arrêté : reconstruction laissée au prochain démarrage" else "pas de reconstruction (< $INDEX_REBUILD_MIN_AT_BATCH_END)",
        )
        maybeRebuildIndexAndNotify(force = endRebuild, analyzedForState = analyzedAtEnd)
        notifySmartShuffleIfCrossed()
        // CORRECTIF (revue de stabilité) : les morceaux « ignorés » (traités) et « en échec » (retentés au prochain démarrage) ne comptent
        // plus comme « restants » à relancer : avant, un seul morceau en échec relançait la chaîne de lots à l'infini (REPLACE en boucle),
        // « Analyse en cours… » restait affiché et le compteur ne bougeait plus.
        val stillRemaining = (remaining.size - analyzedInSession - skippedInSession - failedInSession).coerceAtLeast(0)
        progressTracker.update {
            it.copy(
                analyzedCount = analyzedAtStart + analyzedInSession,
                skippedCount = startCounts.skipped + skippedInSession,
                librarySize = allSongs.size,
                isRunning = stillRemaining > 0,
                isWaitingForBackground = false,
            )
        }

        // Auto-relance : rien ne tourne à ce stade (ce doWork() est en train de se
        // terminer), REPLACE est donc sûr ici — voir note de classe.
        if (stillRemaining > 0 && !isStopped) {
            logger.log(DjLogger.Category.EXTRACTION, "Auto-relance : $stillRemaining morceaux restants (hors $failedInSession échec(s) de ce lot, retentés au prochain démarrage)")
            // Un lot lancé en mode forcé enchaîne en mode forcé ; un lot automatique reste soumis à la
            // règle « arrière-plan uniquement ».
            relaunched = true // conserve la location du pipeline pour le successeur (voir doWork)
            enqueueNow(applicationContext, forced = forcedRun)
        } else if (stillRemaining == 0) {
            // Dernier lot terminé : l'analyse est complète, la notification de progression disparaît.
            readinessNotifier.cancelProgress("analyse terminée ($analyzedAtEnd / ${allSongs.size} morceaux analysés, $skippedInSession ignorés, $failedInSession en échec)")
        }

        return Result.success(buildOutputData(analyzedInSession, stillRemaining))
    }

    /**
     * PIPELINE UNIQUE par morceau (voir [AnalysisPipeline]) — s'exécute dans le créneau exclusif :
     *   1. décodage UNIQUE du morceau entier (avant : 3 décodages — bpm/tonalité, embeddings, beat+structure) ;
     *   2. étape bpm/tonalité (ex-ShuffleAnalysisWorker) faite ICI sur ce même PCM si elle n'a pas encore été faite ;
     *   3. embeddings EffNet/MusiCNN sur l'extrait 90 s tiré de ce PCM ;
     *   4. grille de battements + structure sur le PCM entier ; têtes pré-entraînées ; écriture.
     * Points de contrôle ([checkpoint]) entre les étapes : annulation, premier plan, zone sacrée F-Mix.
     * Une FICHE récapitulative (durée de chaque étape) est écrite en fin de morceau.
     * Renvoie le [Outcome] : seul un morceau avec embedding EffNet exploitable compte comme « analysé » (voir DjReadiness.countsOf).
     */
    private suspend fun analyzeOneSong(songId: Long, filePath: String, durationMs: Long): Outcome {
        val unitStart = System.currentTimeMillis()
        val ctx = currentCoroutineContext()
        val abort: () -> Boolean = { !ctx.isActive }
        val song = songRepository.findById(songId) ?: return Outcome.SONG_GONE

        // ── 1) Décodage UNIQUE ──
        val decodeStart = System.currentTimeMillis()
        val shareable = AnalysisPipeline.canShare(durationMs)
        var full: DecodedAudio? = if (shareable) PcmDecoder.decodeToMono16Bit(filePath, shouldAbort = abort) else null
        val decodeMs = System.currentTimeMillis() - decodeStart
        ctx.ensureActive()
        if (shareable && (full == null || full.pcm16Mono.isEmpty())) {
            logger.log(DjLogger.Category.EXTRACTION, "  songId=$songId décodage UNIQUE vide/échoué en ${decodeMs}ms — repli : chaque étape décodera son propre extrait")
            full = null
        } else {
            logger.log(
                DjLogger.Category.EXTRACTION,
                "  songId=$songId décodage UNIQUE (bpm/tonalité + embeddings + beat + structure) en ${decodeMs}ms " +
                        "(sampleRate=${full?.sampleRate} octets=${full?.pcm16Mono?.size ?: 0}" +
                        (if (!shareable) " — durée ${durationMs / 1000}s hors limite de partage : extraits décodés séparément" else "") + ")",
            )
        }
        checkpoint("après décodage de songId=$songId")

        // ── 2) bpm/tonalité (étape intégrée) ──
        val legacyStart = System.currentTimeMillis()
        var legacy = songFeaturesRepository.getFeatures(songId)
        var shuffleStepMs = 0L
        var shuffleStepDone = false
        if (legacy == null && !song.isSmartShuffleAnalyzed) {
            val t = System.currentTimeMillis()
            runIntegratedShuffleStep(song, full)
            shuffleStepMs = System.currentTimeMillis() - t
            shuffleStepDone = true
            legacy = songFeaturesRepository.getFeatures(songId)
            checkpoint("après bpm/tonalité de songId=$songId")
        }
        val bpm = legacy?.bpm ?: 0f
        // CORRECTIF (voir discussion — "bpm=0.0 pour tous les morceaux") : distinguer les
        // deux causes possibles d'un bpm=0/null, sinon impossible à diagnostiquer depuis ce
        // seul log — voir ShuffleAnalysisWorker (catégorie SHUFFLE) pour le détail du calcul
        // lui-même.
        val bpmSourceNote = when {
            legacy == null && song.isSmartShuffleAnalyzed -> "AUCUNE ENTRÉE dans song_features — l'analyse bpm/tonalité de ce morceau a déjà échoué auparavant (flag posé, voir logs SHUFFLE)"
            legacy == null      -> "AUCUNE ENTRÉE dans song_features — l'étape bpm/tonalité intégrée a échoué (voir logs SHUFFLE pour ce songId)"
            legacy.bpm <= 0f    -> "entrée présente mais bpm=0 — tempo non détecté (voir logs SHUFFLE pour ce songId)"
            else                -> if (shuffleStepDone) "OK (calculé dans ce pipeline)" else "OK (déjà calculé)"
        }
        logger.log(
            DjLogger.Category.EXTRACTION,
            "  songId=$songId bpm/tonalité disponibles en ${System.currentTimeMillis() - legacyStart}ms " +
                    "(bpm=$bpm key=${legacy?.musicalKey} mode=${legacy?.mode} tempoConf=${legacy?.tempoConfidence}) — $bpmSourceNote",
        )

        // ── 3) Embeddings ──
        val embedStart = System.currentTimeMillis()
        val ai = embeddingExtractor.extract(song, full)
        val embedMs = System.currentTimeMillis() - embedStart
        val effnetEmbedding = ai?.effnetEmbedding
        val musicnnTags = ai?.musicnnTags
        logger.log(
            DjLogger.Category.EXTRACTION,
            "  songId=$songId embeddings calculés en ${embedMs}ms " +
                    "(effnet=${effnetEmbedding?.size ?: 0} dims, musicnn=${musicnnTags?.size ?: 0} tags)",
        )

        // Point de contrôle intermédiaire : si l'utilisateur est revenu dans l'application pendant le
        // calcul des embeddings (≈15-25 s), on ne lance pas en plus beat + structure.
        checkpoint("après embeddings de songId=$songId")

        // ── 4) Beat + structure sur le PCM entier déjà décodé (repli : décodage séparé si le partage était impossible) ──
        val decoded = full ?: PcmDecoder.decodeToMono16Bit(filePath, shouldAbort = abort)
        ctx.ensureActive()

        val beatStart = System.currentTimeMillis()
        val beatGrid = beatGridExtractor.extract(decoded, bpm)
        val beatMs = System.currentTimeMillis() - beatStart
        logger.log(
            DjLogger.Category.EXTRACTION,
            "  songId=$songId grille de battements en ${beatMs}ms " +
                    "(bpm=${"%.2f".format(beatGrid.bpm)} [song_features=$bpm] phase=${beatGrid.phaseMs}ms confiance=${"%.2f".format(beatGrid.confidence)})",
        )
        // Le BPM de la grille (même calcul que le moteur de mixage) prime sur celui de song_features quand une pulsation est détectée.
        val storedBpm = if (beatGrid.bpm > 0.0) beatGrid.bpm.toFloat() else bpm

        val structStart = System.currentTimeMillis()
        val structure = structureSegmenter.extract(decoded, durationMs)
        val structMs = System.currentTimeMillis() - structStart
        logger.log(
            DjLogger.Category.EXTRACTION,
            "  songId=$songId structure en ${structMs}ms " +
                    "(sortie=${structure.safeExitPointMs}ms entrée=${structure.safeEntryPointMs}ms confiance=${structure.confidence})",
        )

        val headsStart = System.currentTimeMillis()
        val heads = effnetEmbedding?.let { pretrainedHeadsExtractor.extract(it) }
        val headsMs = System.currentTimeMillis() - headsStart
        logger.log(
            DjLogger.Category.EXTRACTION,
            "  songId=$songId têtes pré-entraînées en ${headsMs}ms " +
                    "(style=${heads?.discogsTopStyle} danceability=${heads?.danceability})",
        )

        val entity = DjSongFeaturesEntity(
            songId = songId,
            effnetEmbeddingJson = effnetEmbedding?.let { gson.toJson(it) },
            musicnnTagsJson = musicnnTags?.let { gson.toJson(it) },
            bpm = storedBpm,
            beatPhaseMs = beatGrid.phaseMs,
            beatGridConfidence = beatGrid.confidence,
            safeExitPointMs = structure.safeExitPointMs,
            safeEntryPointMs = structure.safeEntryPointMs,
            structureConfidence = structure.confidence,
            discogsTopStyle = heads?.discogsTopStyle,
            discogsStyleJson = heads?.discogsStyleJson,
            moodThemeJson = heads?.moodThemeJson,
            instrumentJson = heads?.instrumentJson,
            danceability = heads?.danceability,
            musicalKey = legacy?.musicalKey,
            musicalMode = legacy?.mode,
        )
        djFeaturesRepository.upsert(entity)

        val pcmMb = (full?.pcm16Mono?.size ?: decoded?.pcm16Mono?.size ?: 0) / 1_048_576.0
        logger.log(
            DjLogger.Category.EXTRACTION,
            "  songId=$songId FICHE PIPELINE : décodage=${decodeMs}ms | bpm/tonalité=" +
                    (if (shuffleStepDone) "${shuffleStepMs}ms (intégré)" else "déjà fait") +
                    " | embeddings=${embedMs}ms | beat=${beatMs}ms | structure=${structMs}ms | têtes=${headsMs}ms | " +
                    "total=${System.currentTimeMillis() - unitStart}ms | PCM=${"%.1f".format(pcmMb)}Mo (partagé=${full != null})",
        )
        return if (effnetEmbedding != null) Outcome.USABLE else Outcome.UNUSABLE
    }

    /**
     * Étape bpm/tonalité de ShuffleAnalysisWorker, exécutée dans ce pipeline sur le PCM déjà décodé : mêmes écritures
     * (song_features + songs.bpm/flag) que le worker d'origine, mêmes logs (catégorie SHUFFLE). Jamais bloquante : un
     * échec est enregistré (bpm=0) comme le fait ShuffleAnalysisWorker, et l'analyse profonde continue.
     */
    private suspend fun runIntegratedShuffleStep(song: Song, full: DecodedAudio?) {
        val start = System.currentTimeMillis()
        try {
            val features = audioFeatureExtractor.analyzeFile(song, full)
            if (features != null) {
                songFeaturesRepository.upsertFeatures(features)
                songRepository.markSmartShuffleAnalyzed(song.id, features.bpm)
                shuffleStepsDone++
                logger.log(
                    DjLogger.Category.SHUFFLE,
                    "OK songId=${song.id} '${song.title}' — bpm=${features.bpm} tempoConf=${features.tempoConfidence} " +
                            "key=${features.musicalKey} mode=${features.mode} écrit dans song_features en ${System.currentTimeMillis() - start}ms " +
                            "(étape intégrée au pipeline principal, décodage partagé)",
                )
            } else {
                songRepository.markSmartShuffleAnalyzed(song.id, 0f)
                logger.log(
                    DjLogger.Category.SHUFFLE,
                    "ÉCHEC songId=${song.id} '${song.filePath}' — analyzeFile() a retourné null (étape intégrée) — bpm=0 enregistré",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            songRepository.markSmartShuffleAnalyzed(song.id, 0f)
            logger.log(
                DjLogger.Category.SHUFFLE,
                "EXCEPTION songId=${song.id} '${song.filePath}' — ${e::class.simpleName}: ${e.message} (étape intégrée) — bpm=0 enregistré",
            )
            Timber.w(e, "DjDeepAnalysisWorker : échec étape bpm/tonalité pour ${song.filePath}")
        }
    }

    /**
     * Reprend la notification « Smart Shuffle disponible » qu'envoyait ShuffleAnalysisWorker en fin de run : envoyée une
     * seule fois, au franchissement du seuil des 10 morceaux analysés pendant cette session.
     */
    private suspend fun notifySmartShuffleIfCrossed() {
        if (shuffleStepsDone <= 0) return
        try {
            val total = songFeaturesRepository.getAllFeatures().size
            if (total >= 10 && total - shuffleStepsDone < 10) {
                smartShuffleEngine.notifySmartShuffleReady()
                logger.log(DjLogger.Category.SHUFFLE, "Notification Smart Shuffle envoyée ($total pistes analysées, étape intégrée)")
            }
        } catch (e: Exception) {
            logger.log(DjLogger.Category.SHUFFLE, "Échec envoi notification Smart Shuffle — ${e.message}")
        }
    }

    // ── Politique de reconstruction de l'index (persistante — voir INDEX_REBUILD_*) ──
    private val indexPrefs by lazy { applicationContext.getSharedPreferences(INDEX_PREFS, Context.MODE_PRIVATE) }
    private fun lastRebuildAnalyzed(): Int = indexPrefs.getInt(KEY_LAST_REBUILD_ANALYZED, 0)
    private fun rebuildStep(analyzed: Int): Int =
        maxOf(INDEX_REBUILD_MIN_STEP, (analyzed * INDEX_REBUILD_STEP_RATIO).toInt())

    /**
     * CORRECTIF (voir discussion — "Last Last" plante le processus, deux endroits
     * différents constatés : mel-spectrogram/embeddings pendant l'analyse normale, ET
     * décodage pendant repairStaleBeatGrids()). Centralise la mise à l'écart d'un morceau
     * détecté comme ayant fait planter le processus au lancement précédent.
     *
     * Deux cas distincts :
     *   - Le morceau n'a AUCUNE ligne dans dj_song_features (crash pendant l'analyse
     *     complète, avant la moindre écriture) → on crée une ligne minimale, avec le
     *     sentinel beatGridConfidence=-1 dès la création pour qu'elle ne soit JAMAIS
     *     candidate à une réparation future (voir DjSongFeaturesDao.getSongIdsWithMissingBeatGrid).
     *   - Le morceau a DÉJÀ une ligne (crash pendant repairStaleBeatGrids() sur un
     *     morceau déjà analysé par ailleurs — embeddings/structure/têtes déjà présents) →
     *     on ne PATCHE que les champs de grille de battements, pour ne surtout pas
     *     écraser le travail déjà fait.
     */
    private suspend fun handlePoisonedSong(poisonSongId: Long) {
        val existing = djFeaturesRepository.getBySongId(poisonSongId)
        // CORRECTIF (voir discussion — "ça crash encore plus vite qu'avant") : si ce
        // morceau est DÉJÀ marqué avec le sentinel (un essai précédent a réussi à
        // l'écarter mais a ensuite planté PENDANT le diagnostic, avant que clearPending()
        // ne soit atteint côté appelant) — on ne retente SURTOUT PAS le diagnostic
        // (probeAudioFormat touche le même fichier problématique, donc potentiellement
        // aussi risqué). Rien de plus à faire, l'appelant va effacer la marque.
        if (existing?.beatGridConfidence == POISON_BEAT_GRID_CONFIDENCE) {
            logger.log(
                DjLogger.Category.EXTRACTION,
                "songId=$poisonSongId déjà mis à l'écart lors d'un essai précédent " +
                        "(diagnostic non retenté — potentiellement risqué sur ce fichier)",
            )
            return
        }

        // ÉTAPE CRITIQUE, à faire EN PREMIER : marquer le morceau en base AVANT toute
        // autre opération (y compris le diagnostic ci-dessous). Si quoi que ce soit après
        // cette ligne plante le processus, le morceau est déjà correctement écarté pour
        // de bon — seul le message de log/diagnostic manquera, pas grave.
        if (existing != null) {
            djFeaturesRepository.updateBeatGrid(poisonSongId, existing.bpm, 0f, POISON_BEAT_GRID_CONFIDENCE)
        } else {
            djFeaturesRepository.upsert(
                com.fostiva.app.dj.data.entity.DjSongFeaturesEntity(
                    songId = poisonSongId, beatGridConfidence = POISON_BEAT_GRID_CONFIDENCE,
                ),
            )
        }

        // Le pipeline fait aussi l'étape bpm/tonalité : on écarte le morceau de ShuffleAnalysisWorker de la même façon
        // (ligne minimale + flag), sinon il retenterait le décodage du fichier fautif.
        if (songFeaturesRepository.getFeatures(poisonSongId) == null) {
            songFeaturesRepository.upsertFeatures(
                SongFeatures(
                    songId = poisonSongId, bpm = 0f, mfcc = FloatArray(SongFeatures.MFCC_SIZE),
                    musicalKey = null, mode = null, energyRms = 0f,
                ),
            )
            songRepository.markSmartShuffleAnalyzed(poisonSongId, 0f)
        }

        val poisonSong = songRepository.findById(poisonSongId)
        logger.log(
            DjLogger.Category.EXTRACTION,
            "⚠ MISE À L'ÉCART DÉFINITIVE (voir verdict ci-dessus) de songId=$poisonSongId " +
                    "'${poisonSong?.title}' (${poisonSong?.filePath}) — mis à l'écart DÉFINITIVEMENT du " +
                    "DJ IA (reste lisible normalement ailleurs dans l'app).",
        )
        if (existing != null) {
            logger.log(DjLogger.Category.EXTRACTION, "  → ligne existante patchée (embeddings/structure déjà présents conservés)")
        } else {
            logger.log(DjLogger.Category.EXTRACTION, "  → ligne minimale créée (aucune analyse n'avait pu être écrite)")
        }

        // Diagnostic best-effort, EN DERNIER : touche le même fichier problématique (donc
        // potentiellement risqué lui aussi) — mais le morceau est déjà écarté pour de bon
        // à ce stade, donc même si ÇA plante, ce n'est plus un problème (voir le garde
        // "déjà mis à l'écart" tout en haut de cette fonction).
        val diagnostic = probeAudioFormat(poisonSong?.filePath)
        logger.log(
            DjLogger.Category.EXTRACTION,
            "  Diagnostic fichier : $diagnostic. Si ce message revient pour d'autres morceaux, " +
                    "comparer ces diagnostics peut révéler un point commun (format, sample rate, etc.).",
        )
    }

    /**
     * Diagnostic léger (métadonnées du conteneur uniquement, AUCUN décodage réel — donc
     * sans risque de reproduire le crash) : format, durée, sample rate, canaux. Sert à
     * repérer un éventuel point commun si d'autres morceaux venaient à être mis à l'écart.
     */
    private fun probeAudioFormat(filePath: String?): String {
        if (filePath == null) return "chemin introuvable"
        val extractor = android.media.MediaExtractor()
        return try {
            extractor.setDataSource(filePath)
            val info = (0 until extractor.trackCount).mapNotNull { i ->
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: return@mapNotNull null
                if (!mime.startsWith("audio/")) return@mapNotNull null
                val sampleRate = runCatching { format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) }.getOrNull()
                val channels = runCatching { format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) }.getOrNull()
                val durationUs = runCatching { format.getLong(android.media.MediaFormat.KEY_DURATION) }.getOrNull()
                "mime=$mime sampleRate=$sampleRate canaux=$channels durée=${durationUs?.let { it / 1_000_000 }}s"
            }
            info.joinToString("; ").ifEmpty { "aucune piste audio détectée par MediaExtractor" }
        } catch (e: Exception) {
            "échec sondage MediaExtractor (${e::class.simpleName}: ${e.message})"
        } finally {
            extractor.release()
        }
    }

    /**
     * Voir note d'appel dans [runAnalysis]. Ne recalcule QUE bpm/phase/confiance de la
     * grille de battements pour les morceaux déjà indexés avec bpm<=0 ou
     * beatGridConfidence<=0, à condition que song_features ait entre-temps un bpm réel
     * (>0) à offrir — sinon on logue et on passe au suivant (pas la peine de redécoder
     * l'audio pour rien).
     */
    private suspend fun repairStaleBeatGrids() {
        val staleIds = djFeaturesRepository.getSongIdsWithMissingBeatGrid()
        if (staleIds.isEmpty()) {
            logger.log(DjLogger.Category.EXTRACTION, "Réparation grille de battements : rien à réparer (0 entrée à bpm<=0)")
            return
        }
        logger.log(
            DjLogger.Category.EXTRACTION,
            "Réparation grille de battements : ${staleIds.size} entrées candidates (bpm<=0 ou beatGridConf<=0)",
        )

        var repaired = 0
        var stillWaiting = 0
        for (songId in staleIds) {
            if (isStopped) break
            val fresh = songFeaturesRepository.getFeatures(songId)
            if (fresh == null) {
                stillWaiting++
                continue // pas encore d'entrée song_features pour ce morceau — rien à réparer pour l'instant
            }
            val song = songRepository.findById(songId) ?: continue
            val repairStart = System.currentTimeMillis()
            // CORRECTIF (voir discussion — "Last Last" plante aussi PENDANT cette
            // réparation, pas seulement pendant l'analyse normale) : même garde-fou que la
            // boucle principale — voir DjCrashGuard. Sans ça, un morceau qui plante ici
            // provoquait exactement la même boucle de crash au lancement suivant.
            try {
                checkpoint("réparation de songId=$songId")
                val ctxRepair = currentCoroutineContext()
                val beatGrid = AnalysisPipeline.exclusive(
                    owner = "DEEP-réparation songId=$songId",
                    onContended = { waited, heldBy -> logger.log(DjLogger.Category.EXTRACTION, "attente du créneau d'analyse ${waited}ms (occupé par $heldBy) avant réparation songId=$songId") },
                ) {
                    crashGuard.markPending(songId)
                    val d = PcmDecoder.decodeToMono16Bit(song.filePath, shouldAbort = { !ctxRepair.isActive })
                    beatGridExtractor.extract(d, fresh.bpm)
                }
                val repairedBpm = if (beatGrid.bpm > 0.0) beatGrid.bpm.toFloat() else fresh.bpm
                djFeaturesRepository.updateBeatGrid(songId, repairedBpm, beatGrid.phaseMs, beatGrid.confidence)
                repaired++
                logger.log(
                    DjLogger.Category.EXTRACTION,
                    "  RÉPARÉ songId=$songId — nouveau bpm=$repairedBpm (song_features=${fresh.bpm}) phase=${beatGrid.phaseMs}ms " +
                            "confiance=${beatGrid.confidence} en ${System.currentTimeMillis() - repairStart}ms",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.log(DjLogger.Category.EXTRACTION, "ÉCHEC réparation songId=$songId — ${e.message}")
                Timber.w(e, "DjDeepAnalysisWorker : échec réparation grille pour ${song.filePath}")
            } finally {
                crashGuard.clearPending(songId)
            }
        }
        logger.log(
            DjLogger.Category.EXTRACTION,
            "Réparation grille de battements terminée — $repaired réparées, $stillWaiting toujours sans bpm exploitable dans song_features",
        )
    }

    private suspend fun maybeRebuildIndexAndNotify(force: Boolean, analyzedForState: Int) {
        // Compteurs recalculés depuis la base (source unique) : plus de lignes orphelines ni de morceaux sans embedding dans « analysés ».
        val counts = currentCounts()
        val analyzedCount = counts.analyzed
        if (analyzedCount < INDEX_REBUILD_MIN_ANALYZED) {
            logger.log(DjLogger.Category.INDEX, "Trop peu de morceaux analysés ($analyzedCount) pour reconstruire l'index")
            return
        }

        if (force) {
            logger.log(DjLogger.Category.INDEX, "Reconstruction de l'index (clusters + graphe KNN)…")
            val start = System.currentTimeMillis()
            try {
                // Créneau exclusif : pas de reconstruction pendant qu'une analyse tourne (et inversement).
                AnalysisPipeline.exclusive(
                    owner = "DEEP-index",
                    onContended = { waited, heldBy -> logger.log(DjLogger.Category.INDEX, "attente du créneau d'analyse ${waited}ms (occupé par $heldBy) avant reconstruction de l'index") },
                ) {
                    val clusterCount = clusterBuilder.rebuild()
                    logger.log(DjLogger.Category.INDEX, "ClusterBuilder.rebuild() ok — $clusterCount clusters, passage à KnnGraphBuilder")
                    val indexedCount = knnGraphBuilder.rebuildAll()
                    logger.log(
                        DjLogger.Category.INDEX,
                        "Index reconstruit en ${System.currentTimeMillis() - start}ms — clusters=$clusterCount morceaux indexés=$indexedCount",
                    )
                }
                // Compteur persistant : mémorisé seulement après une reconstruction RÉUSSIE.
                indexPrefs.edit().putInt(KEY_LAST_REBUILD_ANALYZED, analyzedForState).apply()
            } catch (e: CancellationException) {
                logger.log(DjLogger.Category.INDEX, "Reconstruction de l'index INTERROMPUE (worker arrêté) — reprise au prochain démarrage")
                throw e
            } catch (e: Exception) {
                logger.log(
                    DjLogger.Category.INDEX,
                    "ÉCHEC reconstruction index — ${e::class.simpleName}: ${e.message} | origine : ${e.stackTrace.firstOrNull()}",
                )
                Timber.w(e, "DjDeepAnalysisWorker : échec reconstruction index")
            }
        }
        val indexedCount = djGraphRepository.indexedSongCount()
        progressTracker.update { it.copy(indexedCount = indexedCount) }
        val librarySize = counts.library
        if (DjChargingScheduler.isQuiet(applicationContext)) {
            logger.log(DjLogger.Category.INDEX, "[Charge] mode discret (chargeur branché, écran éteint) : annonce « DJ prêt » reportée au prochain passage")
        } else {
            readinessNotifier.notifyIfJustBecameReady(analyzedCount, indexedCount, librarySize)
        }
        val readiness = DjReadiness.evaluate(analyzedCount, indexedCount, librarySize)
        progressTracker.update {
            it.copy(isReady = readiness.ready, analyzedCount = counts.analyzed, skippedCount = counts.skipped, librarySize = counts.library)
        }
        logger.log(DjLogger.Category.INDEX, "État disponibilité : ${readiness.logLine()} | ${counts.logLine()}")
    }

    /** Décompte courant relu en base (source unique — voir [DjReadiness.countsOf]). */
    private suspend fun currentCounts(): DjReadiness.Counts {
        val active = songRepository.getAllSongsByPriority().mapTo(HashSet()) { it.id }
        val rows = djFeaturesRepository.getAnalyzedRows()
        return DjReadiness.countsOf(active, rows.map { it.songId }, rows.filter { it.usable }.mapTo(HashSet()) { it.songId })
    }

    /**
     * CONTRÔLE DE COHÉRENCE (fin de lot) : compare ce que la session croit avoir fait (départ + analysés/ignorés de la session) à
     * ce que la base contient réellement. Un écart = désynchronisation entre chiffres et analyses réelles : il est journalisé en
     * clair (« DÉSYNCHRONISATION ») pour être repéré à la simple lecture des logs. Les compteurs affichés viennent de la base
     * ([currentCounts]), donc l'écran reste exact même en cas d'écart.
     */
    private suspend fun verifyCounts(expectedAnalyzed: Int, expectedSkipped: Int) {
        try {
            val real = currentCounts()
            val ok = real.analyzed == expectedAnalyzed && real.skipped == expectedSkipped
            logger.log(
                DjLogger.Category.EXTRACTION,
                if (ok) "CONTRÔLE COHÉRENCE OK — attendu analysés=$expectedAnalyzed ignorés=$expectedSkipped = base (${real.logLine()})"
                else "⚠ DÉSYNCHRONISATION — attendu analysés=$expectedAnalyzed ignorés=$expectedSkipped mais base : ${real.logLine()} " +
                        "(analyses concurrentes, suppression de morceaux ou écriture perdue ? l'affichage suit la base)",
            )
            if (real.analyzed + real.skipped + real.pending != real.library) {
                logger.log(DjLogger.Category.EXTRACTION, "⚠ INVARIANT VIOLÉ — analysés+ignorés+en attente ≠ bibliothèque (${real.logLine()})")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.log(DjLogger.Category.EXTRACTION, "Contrôle de cohérence impossible — ${e::class.simpleName}: ${e.message}")
        }
    }

    /**
     * Retire de dj_song_features les lignes de morceaux qui n'existent plus du tout dans la bibliothèque (supprimés). Les morceaux
     * seulement « manquants » (fichier absent) sont conservés : ils peuvent revenir. Garde-fou : table des morceaux vide = on ne purge rien.
     */
    private suspend fun purgeOrphanRows(rows: List<DjAnalyzedRow>): List<DjAnalyzedRow> {
        val knownIds = songRepository.getAllSongsByIdMap().keys
        if (knownIds.isEmpty()) {
            logger.log(DjLogger.Category.EXTRACTION, "Purge des orphelins ignorée : aucune chanson connue en base (garde-fou, ${rows.size} lignes conservées)")
            return rows
        }
        val orphanIds = rows.filter { it.songId !in knownIds }.map { it.songId }
        if (orphanIds.isEmpty()) return rows
        return try {
            val deleted = djFeaturesRepository.deleteBySongIds(orphanIds)
            orphansPurged = deleted
            logger.log(DjLogger.Category.EXTRACTION, "Purge des orphelins : $deleted ligne(s) de dj_song_features retirée(s) (morceaux supprimés de la bibliothèque) — ex. songId=${orphanIds.take(5)}")
            rows.filter { it.songId in knownIds }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.log(DjLogger.Category.EXTRACTION, "Purge des orphelins IMPOSSIBLE — ${e::class.simpleName}: ${e.message} (lignes conservées)")
            rows
        }
    }

    /**
     * Met à jour l'UNIQUE notification de progression (voir [com.fostiva.app.dj.util.DjReadinessNotifier]).
     * [analyzed] = compteur de la session, [totalRemaining] = restantes au début du lot : le notifier en déduit les totaux
     * RÉELS (« analysés / bibliothèque entière ») pour que le chiffre ne reparte jamais de zéro d'un lot à l'autre.
     */
    private fun updateProgressNotification(analyzed: Int, totalRemaining: Int, librarySize: Int) {
        try {
            // Mode discret : aucune notification de progression pendant la charge écran éteint (et on retire celle qui traînerait).
            if (DjChargingScheduler.isQuiet(applicationContext)) {
                readinessNotifier.cancelProgress("mode discret (charge, écran éteint)")
                return
            }
            readinessNotifier.postProgress(analyzed, totalRemaining, librarySize)
        } catch (e: Exception) {
            Timber.w(e, "DjDeepAnalysisWorker : échec notification de progression (non bloquant)")
        }
    }

    private fun buildOutputData(analyzed: Int, remaining: Int): Data =
        workDataOf(KEY_ANALYZED_COUNT to analyzed, KEY_TOTAL_REMAINING to remaining)
}