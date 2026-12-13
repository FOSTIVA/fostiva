package com.fostiva.app.shuffle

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
import com.fostiva.app.dj.analysis.AnalysisPipeline
import com.fostiva.app.dj.transition.MixLoadGate
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.util.AppForegroundTracker
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import timber.log.Timber

/**
 * Fostiva — CORRECTIF DEFINITIF (voir discussion) : n'utilise plus
 * @HiltWorker/@AssistedInject (echouait systematiquement avec
 * NoSuchMethodException dans ce projet, cause non identifiee malgre plusieurs
 * pistes de configuration testees — voir DjDeepAnalysisWorker pour le detail).
 * Constructeur standard (Context, WorkerParameters), dependances resolues
 * manuellement via ShuffleWorkerEntryPoint.
 *
 * CORRECTIF (vitesse — voir discussion du 26/08) : setExpedited()/getForegroundInfo()
 * réintroduits, correctement cette fois. L'ancienne tentative avait été abandonnée par
 * crainte de crash faute de déclaration manifeste — la vraie cause du risque était
 * l'absence de la permission FOREGROUND_SERVICE_DATA_SYNC (requise à partir d'Android 14)
 * ET l'appel du constructeur ForegroundInfo(id, notification, type) sur des API < 29 où il
 * n'existe pas. Voir buildForegroundInfo() ci-dessous — gérés maintenant explicitement.
 * AUCUN <service> personnalisé n'est nécessaire : WorkManager fournit et déclare déjà le
 * sien (SystemForegroundService). Sans ça, ce worker (comme DjDeepAnalysisWorker) se
 * faisait tuer par le système toutes les ~2 minutes dès que l'app quittait le premier plan
 * (voir logs du 26/08 — "Job was cancelled" à répétition, chaque redémarrage reperdant le
 * décodage en cours d'un morceau).
 *
 * CORRECTIF (voir discussion du 29/08 — "ça crash à chaque lancement") : getForegroundInfo()/
 * setForeground() finalement SUPPRIMÉS (setExpedited() conservé seul). Dans presque tous les
 * logs, setForeground() échouait avec ForegroundServiceStartNotAllowedException et
 * retombait proprement en tâche de fond (comportement voulu, sans risque). Mais dès qu'il a
 * fini par RÉUSSIR (5 lancements sur 6 dans un lot de logs, sans le message d'échec habituel),
 * l'app s'est mise à planter systématiquement et quasi instantanément à chaque lancement —
 * corrélation trop forte pour être fortuite. Le test d'endurance du 26/08 avait déjà montré
 * qu'un run de 13+ minutes sans coupure était possible avec setExpedited() SEUL, sans jamais
 * avoir besoin de la promotion foreground — son gain était spéculatif, son risque est
 * maintenant confirmé. Rapport bénéfice/risque défavorable : supprimé.
 *
 * CORRECTIF MAJEUR (voir discussion — "bpm=0.0 pour TOUS les morceaux") : ce worker avait
 * DEUX bugs qui, combinés, garantissaient un bpm=0/tonalité=null permanent :
 *
 *   1. Il n'était jamais planifié au démarrage normal de l'app — seulement après un scan
 *      de bibliothèque qui se termine (MainActivity.triggerScanIfNeeded(), lui-même
 *      conditionné à autoScan/firstLaunch). Sur une bibliothèque déjà scannée (le cas
 *      normal après le premier lancement), ce worker ne tournait donc JAMAIS. Corrigé :
 *      voir [enqueueIfNotRunning] ci-dessous + appel inconditionnel dans MainActivity,
 *      au même endroit que DjDeepAnalysisWorker.enqueueIfNotRunning().
 *
 *   2. Même quand il tournait, il n'écrivait le bpm QUE dans la colonne `songs.bpm` (via
 *      markSmartShuffleAnalyzed) — jamais dans la table `song_features`, qui est la SEULE
 *      source lue par DjDeepAnalysisWorker (via SongFeaturesRepository.getFeatures). Le
 *      calcul était donc fait mais son résultat jeté. Corrigé : ajout de l'appel
 *      `songFeaturesRepository.upsertFeatures(features)` ci-dessous.
 */
class ShuffleAnalysisWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    companion object {
        const val WORK_TAG = "shuffle_analysis"
        const val KEY_PROGRESS_CURRENT = "progress_current"
        const val KEY_PROGRESS_TOTAL   = "progress_total"
        const val KEY_ANALYZED_COUNT   = "analyzed_count"
        const val KEY_TOTAL_REMAINING  = "total_remaining"
        /** true = lancement EXPLICITE de l'utilisateur (« Forcer l'analyse ») : travaille même au premier plan. */
        const val KEY_FORCED           = "forced"
        private const val BATCH_SIZE = 10

        fun buildRequest(forced: Boolean = false): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<ShuffleAnalysisWorker>()
                .addTag(WORK_TAG)
                .setInputData(workDataOf(KEY_FORCED to forced))
                // CORRECTIF (vitesse) : demande un traitement "expedited" — priorité plus
                // haute côté système, protégé (dans une certaine mesure) des coupures
                // agressives infligées au travail de fond ordinaire. RUN_AS_NON_EXPEDITED_
                // WORK_REQUEST : si le quota système d'expedited work est déjà épuisé,
                // WorkManager rejoue automatiquement ce travail en tâche de fond normale
                // plutôt que d'échouer — jamais bloquant.
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()

        /**
         * RÉSERVÉ aux déclenchements explicites (bouton "Forcer l'analyse") — voir la
         * même règle documentée sur DjDeepAnalysisWorker.enqueueNow(). REPLACE annule
         * tout travail en cours.
         */
        fun enqueueNow(context: Context, forced: Boolean = true) {
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_TAG, ExistingWorkPolicy.REPLACE, buildRequest(forced))
        }

        /**
         * CORRECTIF (voir discussion — bug n°1 ci-dessus) : à utiliser pour TOUS les
         * déclenchements automatiques/passifs (démarrage de l'app, etc.) — KEEP ne
         * touche pas à un travail déjà en cours ou en attente. Manquait totalement
         * avant ce correctif, ce qui laissait ce worker sans AUCUN point d'entrée fiable.
         */
        fun enqueueIfNotRunning(context: Context) {
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_TAG, ExistingWorkPolicy.KEEP, buildRequest())
        }
    }

    private val entryPoint: ShuffleWorkerEntryPoint by lazy {
        EntryPointAccessors.fromApplication(applicationContext, ShuffleWorkerEntryPoint::class.java)
    }
    private val songRepository get() = entryPoint.songRepository()
    private val audioFeatureExtractor get() = entryPoint.audioFeatureExtractor()
    private val smartShuffleEngine get() = entryPoint.smartShuffleEngine()
    private val songFeaturesRepository get() = entryPoint.songFeaturesRepository()
    private val logger get() = entryPoint.djLogger()

    // NOTIFICATION : ce worker ne publie PLUS de notification de progression. L'utilisateur n'en voyait deux (celle-ci, id 9001,
    // et celle de DjDeepAnalysisWorker, id 9003) pour une seule et même analyse DJ. L'unique indicateur est désormais publié par
    // DjDeepAnalysisWorker via DjReadinessNotifier.postProgress (voir cette classe) ; la progression de CE worker reste visible
    // dans les journaux (catégorie SHUFFLE) et via setProgress().
    // CORRECTIF (voir discussion — "Last Last" fait planter le processus entier de façon
    // reproductible côté DjDeepAnalysisWorker) : même mécanisme ici par cohérence — ce
    // worker fait aussi du décodage natif (PcmDecoder/MediaCodec, TarsosDSP) qui pourrait
    // en théorie planter de la même façon sur un fichier problématique. Voir DjCrashGuard.
    private val crashGuard by lazy { com.fostiva.app.dj.util.DjCrashGuard(applicationContext, com.fostiva.app.dj.util.DjCrashGuard.NAMESPACE_SHUFFLE) }

    override suspend fun doWork(): Result = try {
        runAnalysis()
    } catch (e: CancellationException) {
        // CORRECTIF (revue de stabilité — « ÉCHEC GLOBAL … Job was cancelled » + « ✗ ERREUR » à chaque « Forcer l'analyse ») : une
        // annulation (arrêt système, remplacement par un lancement forcé, ou effacement devant le pipeline principal) est NORMALE.
        // Elle était avalée ici et journalisée comme une erreur. On la relance (contrat des coroutines) et on la trace comme telle.
        logger.log(DjLogger.Category.SHUFFLE, "Exécution ARRÊTÉE (${e.message}) — arrêt système ou remplacement : ce n'est PAS un échec, les morceaux non terminés seront repris")
        throw e
    } catch (e: Throwable) {
        logger.log(DjLogger.Category.SHUFFLE, "ÉCHEC GLOBAL doWork() — ${e::class.simpleName}: ${e.message}")
        Timber.e(e, "ShuffleAnalysisWorker : échec global")
        Result.failure()
    }

    /**
     * L'analyse ne travaille QUE lorsque l'application est en arrière-plan (voir AppForegroundTracker) :
     * décodage + DSP monopolisent plusieurs cœurs et faisaient ramer l'interface, les stats et la lecture.
     * Suspendu (aucun calcul) tant que l'application est visible ; sans effet pour un lancement forcé.
     */
    private suspend fun waitForBackground(where: String) {
        if (inputData.getBoolean(KEY_FORCED, false)) return
        if (!AppForegroundTracker.isForeground.value) return
        val since = System.currentTimeMillis()
        logger.log(DjLogger.Category.SHUFFLE, "PAUSE ($where) : application au premier plan — analyse suspendue jusqu'au retour en arrière-plan")
        AppForegroundTracker.awaitBackground()
        logger.log(
            DjLogger.Category.SHUFFLE,
            "REPRISE ($where) : application en arrière-plan — pause de ${(System.currentTimeMillis() - since) / 1000}s",
        )
    }

    private suspend fun runAnalysis(): Result {
        logger.log(
            DjLogger.Category.SHUFFLE,
            "=== doWork() démarré (runAttemptCount=$runAttemptCount, forcé=${inputData.getBoolean(KEY_FORCED, false)}, " +
                    "premierPlan=${AppForegroundTracker.isForeground.value}) ===",
        )
        // AVANT tout travail (y compris les requêtes de démarrage) : au premier plan, on attend.
        waitForBackground("démarrage")

        // CORRECTIF (voir discussion — DjCrashGuard, même mécanisme que
        // DjDeepAnalysisWorker) : détecte un morceau resté "en cours" au lancement
        // précédent (crash natif probable pendant analyzeFile()) et le met à l'écart.
        // CORRECTIF (voir discussion — "ça crash encore plus vite qu'avant" côté
        // DjDeepAnalysisWorker) : on écrit AVANT d'effacer la marque "en cours" — voir
        // DjCrashGuard.peekPendingCrash() pour le détail de pourquoi l'ancien ordre
        // (effacer avant de traiter) pouvait perdre la marque si le traitement plantait.
        if (crashGuard.hasPendingFromThisProcess()) {
            logger.log(
                DjLogger.Category.SHUFFLE,
                "Marque « en cours » laissée par une instance précédente de CE processus (redémarrage du worker) — " +
                        "pas un crash, aucun morceau mis à l'écart.",
            )
        }
        crashGuard.peekPendingCrash()?.let { poisonSongId ->
            // CORRECTIF (voir DjCrashGuard.judgePendingCrash — log-20261101 : morceaux sains blacklistés à tort après un
            // arrêt extérieur du processus) : la raison fournie par le système décide ; cas incertain → 2 échecs consécutifs.
            val verdict = crashGuard.judgePendingCrash(poisonSongId)
            val poisonSong = songRepository.findById(poisonSongId)
            logger.log(
                DjLogger.Category.SHUFFLE,
                "Processus précédent mort pendant l'analyse bpm/tonalité de songId=$poisonSongId '${poisonSong?.title}' — " +
                        "raison système : ${verdict.exitDescription} — décision : ${verdict.explanation}",
            )
            if (verdict.blacklist) {
                // IMPORTANT : écrire aussi une entrée (même vide) dans song_features, pas
                // seulement le flag — sinon resetShuffleFlagsMissingFeatures() (voir plus bas)
                // considérerait ce morceau comme "séquelle de l'ancien bug" et le remettrait en
                // file d'attente à CHAQUE lancement, annulant cette protection immédiatement.
                songFeaturesRepository.upsertFeatures(
                    com.fostiva.app.data.model.SongFeatures(
                        songId = poisonSongId, bpm = 0f, mfcc = FloatArray(com.fostiva.app.data.model.SongFeatures.MFCC_SIZE),
                        musicalKey = null, mode = null, energyRms = 0f,
                    ),
                )
                songRepository.markSmartShuffleAnalyzed(poisonSongId, 0f)
                logger.log(
                    DjLogger.Category.SHUFFLE,
                    "⚠ MISE À L'ÉCART DÉFINITIVE de songId=$poisonSongId '${poisonSong?.title}' (${poisonSong?.filePath}) — " +
                            "bpm=0 enregistré, ne sera plus retenté",
                )
            }
            crashGuard.clearPending()
        }

        // CORRECTIF (session du 26/08 — voir note sur SongDao.resetShuffleFlagsMissingFeatures) :
        // répare les séquelles de l'ancien bug (flag "analysé" posé sans écriture réelle dans
        // song_features) — sinon ces morceaux resteraient bloqués à bpm=0 pour toujours, le
        // filtre is_smart_shuffle_analyzed les excluant silencieusement de tout futur passage.
        val resetCount = songRepository.resetShuffleFlagsMissingFeatures()
        if (resetCount > 0) {
            logger.log(
                DjLogger.Category.SHUFFLE,
                "Réparation flags : $resetCount morceaux remis à 'non analysé' " +
                        "(flag posé par l'ancien bug sans entrée dans song_features)",
            )
        }

        // PIPELINE UNIQUE (voir AnalysisPipeline) : tant que DjDeepAnalysisWorker travaille, c'est LUI qui réalise l'étape
        // bpm/tonalité, sur le même décodage que ses embeddings. Ce worker ne doit ni doubler ce travail ni tourner en
        // parallèle : il s'efface, et sera relancé par DjDeepAnalysisWorker dès que celui-ci s'arrête.
        if (AnalysisPipeline.isDeepPipelineActive()) {
            logger.log(DjLogger.Category.SHUFFLE, "Pipeline principal (DEEP) actif — étape bpm/tonalité réalisée par lui sur le décodage partagé : ce worker s'efface")
            return Result.success(workDataOf(KEY_ANALYZED_COUNT to 0, KEY_TOTAL_REMAINING to songRepository.countUnanalyzedSongs()))
        }

        val totalToAnalyze = songRepository.countUnanalyzedSongs()
        if (totalToAnalyze == 0) {
            logger.log(DjLogger.Category.SHUFFLE, "Rien à analyser (toutes les pistes ont déjà un flag is_smart_shuffle_analyzed=1)")
            return Result.success(workDataOf(KEY_ANALYZED_COUNT to 0, KEY_TOTAL_REMAINING to 0))
        }
        logger.log(DjLogger.Category.SHUFFLE, "$totalToAnalyze pistes à analyser (bpm/tonalité)")
        var analyzedInSession = 0
        var failedInSession = 0
        setProgress(buildProgressData(0, totalToAnalyze))

        while (true) {
            // CORRECTIF (vitesse — voir note sur SongDao.getUnanalyzedSongsByPriority) :
            // priorité aux morceaux déjà écoutés (les plus récents d'abord) puis aux plus
            // récemment ajoutés — au lieu d'un ordre SQLite non garanti.
            val batch = songRepository.getUnanalyzedSongsByPriority(BATCH_SIZE)
            if (batch.isEmpty()) break
            batch.forEach { song ->
                if (isStopped) {
                    logger.log(
                        DjLogger.Category.SHUFFLE,
                        "Worker arrêté par le système après $analyzedInSession pistes ($failedInSession échecs)",
                    )
                    return Result.success(buildOutputData(analyzedInSession))
                }
                waitForBackground("avant songId=${song.id}")
                if (isStopped) return Result.success(buildOutputData(analyzedInSession))
                // Zone sacrée F-Mix : le CPU reste libre pour la lecture (même règle que le pipeline principal).
                val coolWait = MixLoadGate.awaitCool(stopped = { isStopped })
                if (coolWait > 0L) logger.log(DjLogger.Category.SHUFFLE, "analyse en pause ${coolWait}ms (zone sacrée F-Mix) avant songId=${song.id}")
                if (isStopped) return Result.success(buildOutputData(analyzedInSession))
                if (AnalysisPipeline.isDeepPipelineActive()) {
                    logger.log(DjLogger.Category.SHUFFLE, "Pipeline principal (DEEP) repris — ce worker s'efface après $analyzedInSession pistes")
                    return Result.success(buildOutputData(analyzedInSession, songRepository.countUnanalyzedSongs()))
                }
                val songStart = System.currentTimeMillis()
                // CORRECTIF (voir DjCrashGuard) : marque AVANT l'opération risquée, effacée
                // dans le `finally` ci-dessous quel que soit le dénouement normal.
                try {
                    val ctxShuffle = currentCoroutineContext()
                    // CRÉNEAU EXCLUSIF (voir AnalysisPipeline) : jamais en même temps que le pipeline principal ni qu'une
                    // reconstruction d'index. Marque « en cours » posée seulement une fois le créneau obtenu.
                    val features = AnalysisPipeline.exclusive(
                        owner = "SHUFFLE songId=${song.id}",
                        onContended = { waited, heldBy ->
                            logger.log(DjLogger.Category.SHUFFLE, "attente du créneau d'analyse ${waited}ms (occupé par $heldBy) avant songId=${song.id}")
                        },
                    ) {
                        crashGuard.markPending(song.id)
                        audioFeatureExtractor.analyzeFile(song, shouldAbort = { !ctxShuffle.isActive })
                    }
                    crashGuard.clearStrikes(song.id)
                    if (features != null) {
                        // CORRECTIF (voir note de classe, bug n°2) : écrire dans LES DEUX
                        // endroits — song_features (lu par DjDeepAnalysisWorker) ET
                        // songs.bpm (lu par l'ancien flag d'analyse / UI Smart Shuffle).
                        songFeaturesRepository.upsertFeatures(features)
                        songRepository.markSmartShuffleAnalyzed(song.id, features.bpm)
                        analyzedInSession++
                        logger.log(
                            DjLogger.Category.SHUFFLE,
                            "OK songId=${song.id} '${song.title}' — bpm=${features.bpm} " +
                                    "tempoConf=${features.tempoConfidence} key=${features.musicalKey} " +
                                    "mode=${features.mode} écrit dans song_features en " +
                                    "${System.currentTimeMillis() - songStart}ms",
                        )
                    } else {
                        // Pas de ligne song_features écrite ici volontairement (analyzeFile()
                        // a échoué avant d'obtenir des features exploitables — voir logs
                        // SHUFFLE ci-dessus pour la cause précise : décodage ou dispatcher).
                        // DjDeepAnalysisWorker lira alors "aucune entrée" plutôt qu'un faux
                        // enregistrement à 0, ce qui reste distinguable dans ses propres logs.
                        songRepository.markSmartShuffleAnalyzed(song.id, 0f)
                        failedInSession++
                        logger.log(
                            DjLogger.Category.SHUFFLE,
                            "ÉCHEC songId=${song.id} '${song.filePath}' — analyzeFile() a retourné null " +
                                    "(voir logs ci-dessus pour la cause : décodage/dispatcher) — bpm=0 enregistré",
                        )
                    }
                } catch (e: CancellationException) {
                    // CORRECTIF (session du 26/08 — logs log-20260826_104520.txt, songId=672) :
                    // JobCancellationException hérite d'Exception — un simple
                    // "catch (e: Exception)" l'avalait et écrivait quand même
                    // markSmartShuffleAnalyzed(id, 0f), marquant à tort ce morceau comme
                    // "analysé avec bpm=0" alors qu'il n'a en réalité jamais été traité (le
                    // système a juste arrêté le worker). Ne JAMAIS avaler une annulation de
                    // coroutine : on la relance immédiatement, le morceau reste flag=0 et
                    // sera repris tel quel au prochain lancement — pas d'écriture DB ici.
                    logger.log(
                        DjLogger.Category.SHUFFLE,
                        "ANNULATION songId=${song.id} '${song.filePath}' — worker arrêté par le système, " +
                                "morceau laissé tel quel (sera repris au prochain lancement)",
                    )
                    throw e
                } catch (e: Exception) {
                    failedInSession++
                    crashGuard.clearStrikes(song.id) // échec GÉRÉ : le processus a survécu
                    logger.log(
                        DjLogger.Category.SHUFFLE,
                        "EXCEPTION songId=${song.id} '${song.filePath}' — ${e::class.simpleName}: ${e.message} — bpm=0 enregistré",
                    )
                    Timber.w(e, "ShuffleAnalysisWorker : échec pour ${song.filePath}")
                    songRepository.markSmartShuffleAnalyzed(song.id, 0f)
                } finally {
                    // Atteint dans tous les cas SAUF crash natif (process tué avant d'y
                    // arriver) — c'est précisément ce qu'on veut détecter.
                    crashGuard.clearPending(song.id)
                }
                setProgress(buildProgressData(analyzedInSession, totalToAnalyze))
                if ((analyzedInSession + failedInSession) % 3 == 0) {
                    logger.log(
                        DjLogger.Category.SHUFFLE,
                        "Progression : $analyzedInSession analysées / $failedInSession échecs sur $totalToAnalyze (aucune notification : l'indicateur unique est celui du DJ)",
                    )
                }
            }
            logger.log(
                DjLogger.Category.SHUFFLE,
                "=== Lot terminé — $analyzedInSession analysées / $failedInSession échecs jusqu'ici ===",
            )
        }

        val remaining = songRepository.countUnanalyzedSongs()
        logger.log(
            DjLogger.Category.SHUFFLE,
            "=== doWork() terminé — $analyzedInSession analysées, $failedInSession échecs, $remaining restantes ===",
        )

        val totalAnalyzed = songFeaturesRepository.getAllFeatures().size
        if (totalAnalyzed >= 10) {
            try {
                smartShuffleEngine.notifySmartShuffleReady()
                logger.log(DjLogger.Category.SHUFFLE, "Notification Smart Shuffle envoyée ($totalAnalyzed pistes analysées)")
            } catch (e: Exception) {
                logger.log(DjLogger.Category.SHUFFLE, "Échec envoi notification Smart Shuffle — ${e.message}")
                Timber.w(e, "ShuffleAnalysisWorker : échec envoi notification Smart Shuffle")
            }
        }

        return Result.success(buildOutputData(analyzedInSession, remaining))
    }

    private fun buildProgressData(current: Int, total: Int): Data =
        workDataOf(KEY_PROGRESS_CURRENT to current, KEY_PROGRESS_TOTAL to total)

    private fun buildOutputData(analyzed: Int, remaining: Int = 0): Data =
        workDataOf(KEY_ANALYZED_COUNT to analyzed, KEY_TOTAL_REMAINING to remaining)
}