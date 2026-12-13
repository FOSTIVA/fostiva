package com.fostiva.app.dj.playback

import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.audio.QueueManager
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.dj.session.DjLookaheadConfig
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : maintien du TAMPON de prédictions, côté SERVICE (et non plus dans PlayerViewModel).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER (Android Auto)
 * ════════════════════════════════════════════════════════════════════
 * POURQUOI : cette logique vivait dans PlayerViewModel, donc dans l'interface. En voiture (Android Auto), téléphone verrouillé
 * ou application fermée, aucune interface n'existe : le DJ IA n'aurait plus rien proposé après le morceau en cours. Elle vit
 * désormais ici, dans un singleton démarré par FostivaMediaService ([start]) : le DJ IA fonctionne pareil sur le téléphone, en
 * voiture, écran éteint et application fermée. Le code est celui de PlayerViewModel, déplacé tel quel (même verrou partagé
 * [DjPlaybackController.topUpMutex], mêmes garde-fous), sans doublon : une seule instance au lieu d'une par ViewModel.
 *
 * Reste dans PlayerViewModel : uniquement l'affichage des messages (toasts) du DJ.
 * Journal : catégorie PLAYBACK, préfixe « [DJ-Service] ».
 */
@Singleton
class DjTopUpCoordinator @Inject constructor(
    private val queueManager: QueueManager,
    private val djPlaybackController: DjPlaybackController,
    private val songRepository: SongRepository,
    private val djLogger: DjLogger,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    @Volatile private var dirty = false

    private val isDjSelected: Boolean get() = FostivaMediaService.listenMode.value == ShuffleMode.SMART

    private fun log(msg: String) = djLogger.log(DjLogger.Category.PLAYBACK, "[DJ-Service] $msg")
    private fun emitState() { FostivaMediaService.instance?.emitStatePublic() }

    /** Démarre les observateurs (idempotent : le service peut être recréé, un seul jeu d'observateurs existe). */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        log("coordinateur démarré (service) — le DJ IA ne dépend plus de l'interface")

        // Changement de morceau → on complète le tampon.
        scope.launch(Dispatchers.Main.immediate) {
            FostivaMediaService.playbackState.map { it.currentSong?.id }.distinctUntilChanged().collect { id ->
                if (id != null && isDjSelected) requestTopUp("changement de morceau (song=$id)")
            }
        }
        // Tampon réduit (propositions rejetées…) en mode DJ IA → on complète.
        scope.launch(Dispatchers.Main.immediate) {
            FostivaMediaService.playbackState.map { queueManager.djLookaheadSize }.distinctUntilChanged().collect { size ->
                if (isDjSelected && size < DjLookaheadConfig.LOOKAHEAD_SIZE) requestTopUp("tampon DJ réduit à $size/${DjLookaheadConfig.LOOKAHEAD_SIZE}")
            }
        }
        // Sélection / désélection du mode DJ IA (téléphone OU voiture).
        scope.launch(Dispatchers.Main.immediate) {
            FostivaMediaService.listenMode.map { it == ShuffleMode.SMART }.distinctUntilChanged().collect { selected ->
                if (selected) requestTopUp("mode DJ IA sélectionné")
                else { dirty = false; djPlaybackController.stop() }
            }
        }
    }

    private fun requestTopUp(reason: String) {
        dirty = true
        if (!running.compareAndSet(false, true)) { log("requestTopUp($reason) — passage déjà en cours, il rebouclera"); return }
        scope.launch(Dispatchers.Main.immediate) {
            try {
                while (dirty) { dirty = false; runPass(reason) }
            } catch (e: Exception) {
                djLogger.logError(DjLogger.Category.PLAYBACK, "[DJ-Service] requestTopUp($reason) a échoué", e)
            } finally {
                running.set(false)
                if (dirty) requestTopUp("relance (demande reçue pendant la fin d'un passage)")
            }
        }
    }

    private suspend fun runPass(reason: String) {
        if (!isDjSelected) return
        val current = queueManager.currentSong ?: return
        val t0 = System.currentTimeMillis()

        val readiness = djPlaybackController.readiness()
        if (!readiness.ready) {
            // Pas encore prêt (seuil d'analyse non atteint) : repli aléatoire (1 seul morceau auto, file manuelle jamais touchée).
            if (queueManager.djLookaheadSize == 0) {
                val next = pickRandomFallback(excludeId = current.id)
                if (next != null && queueManager.appendDjLookahead(next)) {
                    emitState()
                    log("runPass($reason) — DJ IA pas prêt (${readiness.logLine()}) : repli aléatoire '${next.title}'")
                }
            }
            return
        }

        if (!djPlaybackController.isActive.value) {
            djPlaybackController.notifyReadyToast()
            val activated = withContext(Dispatchers.Default) { djPlaybackController.takeOver(current.id) }
            if (!activated) { log("runPass($reason) — activation refusée par le contrôleur (seuil d'analyse), repli aléatoire conservé"); return }
            if (!isDjSelected) { log("runPass($reason) — mode DJ IA désactivé pendant l'activation, abandon"); djPlaybackController.stop(); return }
            queueManager.clearDjLookahead()
        }

        log("runPass($reason) — début : tampon=${queueManager.djLookaheadSize}/${DjLookaheadConfig.LOOKAHEAD_SIZE}, manuels=${queueManager.manualCount}, courant='${current.title}'")
        var duplicateRetries = 0
        while (isDjSelected && djPlaybackController.isActive.value && queueManager.djLookaheadSize < DjLookaheadConfig.LOOKAHEAD_SIZE) {
            when (step()) {
                Step.ADDED -> Unit
                Step.STOP -> break
                Step.DUPLICATE -> if (++duplicateRetries > MAX_DUPLICATE_RETRIES) {
                    log("runPass — $duplicateRetries doublons évités d'affilée, arrêt du passage (relancé au prochain changement)")
                    break
                }
            }
        }
        log("runPass($reason) — fin en ${System.currentTimeMillis() - t0}ms, tampon=${queueManager.djLookaheadSize}/${DjLookaheadConfig.LOOKAHEAD_SIZE}")
    }

    private enum class Step { ADDED, STOP, DUPLICATE }

    /** UNE prédiction + son ajout, sous le verrou PARTAGÉ [DjPlaybackController.topUpMutex] (état relu sous le verrou). */
    private suspend fun step(): Step = djPlaybackController.topUpMutex.withLock {
        if (!isDjSelected || !djPlaybackController.isActive.value) return@withLock Step.STOP
        if (queueManager.djLookaheadSize >= DjLookaheadConfig.LOOKAHEAD_SIZE) {
            log("tampon déjà complet (${queueManager.djLookaheadSize}/${DjLookaheadConfig.LOOKAHEAD_SIZE}) — rien à faire")
            return@withLock Step.STOP
        }
        val epoch = queueManager.djEpoch
        val planned = queueManager.djLookaheadSongIds()
        val t1 = System.currentTimeMillis()
        val song = withContext(Dispatchers.Default) {
            djPlaybackController.predictNext(
                planned, queueManager.allKnownSongIds(), queueManager.currentSong?.id,
                queuedManualIds = queueManager.manualSongIds(),
            )
        }
        if (song == null) { log("runPass — aucune prédiction retournée (DJ désactivé ?), arrêt du passage"); return@withLock Step.STOP }
        if (queueManager.djEpoch != epoch) {
            log("runPass — tampon invalidé pendant le calcul de '${song.title}' → prédiction écartée, relance")
            dirty = true
            return@withLock Step.STOP
        }
        if (!queueManager.appendDjLookahead(song)) {
            if (isDjSelected && queueManager.isDjDuplicate(song.id)) {
                log("runPass — DOUBLON ÉVITÉ : '${song.title}' (id=${song.id}) déjà dans la file/le tampon → nouvelle prédiction")
                return@withLock Step.DUPLICATE
            }
            return@withLock Step.STOP
        }
        emitState()
        log("tampon DJ ${queueManager.djLookaheadSize}/${DjLookaheadConfig.LOOKAHEAD_SIZE} : '${song.title}' prédit en ${System.currentTimeMillis() - t1}ms")
        Step.ADDED
    }

    /** Repli aléatoire : parmi les morceaux pas encore lancés dans la séance ; si tous l'ont été, le plus ancien. */
    private suspend fun pickRandomFallback(excludeId: Long): Song? {
        val all = songRepository.getAllSongsAsMap().values.filter { it.id != excludeId && !it.isMissing }
        val rank = HashMap<Long, Int>().also { m -> djPlaybackController.sessionPlayedIds().forEachIndexed { i, id -> m[id] = i } }
        val fresh = all.filter { it.id !in rank }
        return if (fresh.isNotEmpty()) fresh.random() else all.minByOrNull { rank[it.id] ?: Int.MAX_VALUE }
    }

    private companion object { const val MAX_DUPLICATE_RETRIES = 3 }
}