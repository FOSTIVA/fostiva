package com.fostiva.app.shuffle

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.fostiva.app.util.NotificationBranding
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.model.SongFeatures
import com.fostiva.app.data.repository.PlayHistoryRepository
import com.fostiva.app.data.repository.SongFeaturesRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.i18n.LocaleManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Fostiva — Smart Shuffle : DJ Autonome (v5 — DJ IA)
 *
 * AJOUT v5 : tous les calculs de similarité utilisent désormais
 * SimilarityCalculator.bestSimilarity() au lieu de similarity() — bascule
 * automatique vers le pipeline EffNet-Discogs + MusiCNN dès que les deux
 * pistes comparées ont des embeddings IA, sinon repli sur le calcul
 * mathématique v4 ci-dessous (aucun changement de comportement pour les
 * catalogues pas encore analysés par l'IA).
 *
 * ═══════════════════════════════════════════════════════════════════════
 * ANALYSE DES ÉCHECS v3 ET CORRECTIONS v4
 * ═══════════════════════════════════════════════════════════════════════
 *
 * PROBLÈME RACINE : les features audio de bas niveau (MFCC, Chroma, BPM)
 * capturent des ressemblances acoustiques mais pas la "famille stylistique".
 * Afrobeats et Reggaeton partagent BPM ≈ 100, basses lourdes, voix masculines
 * → score similaire. Un titre de Noël swing peut avoir un spectral centroid
 * et une énergie RMS similaires à un titre Afro.
 *
 * SOLUTIONS IMPLÉMENTÉES :
 *
 *  1. VETO MFCC ABSOLU (dans SimilarityCalculator v4)
 *     dist_mfcc > 0.42 → score = 0.0 → candidat éliminé immédiatement.
 *
 *  2. RHYTHM FINGERPRINT (poids 20%, nouveau dans SimilarityCalculator v4)
 *     kick heaviness + densité d'onsets + syncopation proxy.
 *     Discrimine Afro/Reggaeton/Pop/Noël beaucoup mieux que le BPM seul.
 *
 *  3. ANCRAGE DE SESSION TRÈS FORT (65% context + 35% piste courante)
 *     Le contexte de session reflète la moyenne de toutes les pistes jouées.
 *     Si la session est "Afro chaud", même une piste Reggaeton légèrement
 *     différente passe, mais un titre Noël sera bloqué par le veto MFCC.
 *
 *  4. SEUIL RELEVÉ À 0.62 (vs 0.50 avant)
 *     Élimine les faux-positifs de similarité.
 *
 *  5. LOOK-AHEAD ENRICHI AVEC VÉRIFICATION SUCCESSEURS
 *     Le candidat retenu doit avoir au moins UN successeur valide (score > 0.58).
 *     Évite les culs-de-sac : "cette piste passe mais il n'y a rien après".
 *
 *  6. PÉNALITÉ SESSION GRADUÉE
 *     Les pistes récentes (< 5 dans l'historique) ont une pénalité maximale.
 *     Les pistes plus anciennes ont une pénalité décroissante.
 *     → Jamais deux fois de suite, mais possible de revenir plus tard.
 *
 *  7. FILE DE SESSION PERSISTANTE (comme v3)
 *     buildInitialQueue() : calcule une fois, SESSION_QUEUE_SIZE pistes.
 *     refillQueue() : ajoute 1 piste quand il reste < REFILL_THRESHOLD.
 */
@Singleton
class SmartShuffleEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val songRepository     : SongRepository,
    private val featuresRepository : SongFeaturesRepository,
    private val historyRepository  : PlayHistoryRepository,
    private val shuffleWeights     : SmartShuffleWeights,
) {
    companion object {
        const val SESSION_QUEUE_SIZE  = 30
        const val REFILL_THRESHOLD    = 5

        /**
         * Seuil minimum de score pour être inclus dans la file.
         * 0.62 élimine les transitions "acceptables mais mauvaises".
         */
        private const val MIN_SCORE_THRESHOLD = 0.62f

        /**
         * Seuil minimum pour un successeur valide dans le look-ahead.
         * Si aucun successeur n'atteint ce score → candidat rejeté.
         */
        private const val MIN_SUCCESSOR_SCORE = 0.58f

        /** Nombre de candidats évalués dans le look-ahead. */
        private const val LOOKAHEAD_TOP_N = 8

        /** Nombre de successeurs potentiels vérifiés dans le look-ahead. */
        private const val LOOKAHEAD_SUCCESSORS = 50

        /** Pénalité pour une piste jouée lors des N derniers tours de session. */
        private const val RECENT_SESSION_PENALTY    = 0.90f
        private const val RECENT_SESSION_WINDOW     = 10
        private const val OLDER_SESSION_PENALTY     = 0.50f

        /** Pénalité historique globale (toutes sessions). */
        private const val HISTORY_PENALTY_WEIGHT = 0.08f

        private const val MIN_ANALYZED_THRESHOLD = 10
        private const val NOTIF_CHANNEL_ID = "fostiva_smart_shuffle"
        private const val NOTIF_ID_READY   = 2001
    }

    // ── Événements Toast ──────────────────────────────────────────────

    sealed class SmartShuffleEvent {
        data object Ready       : SmartShuffleEvent()
        data object DjActivated : SmartShuffleEvent()
    }

    private val _events = MutableStateFlow<SmartShuffleEvent?>(null)
    val events: StateFlow<SmartShuffleEvent?> = _events.asStateFlow()
    fun consumeEvent() { _events.value = null }

    // ── État de session ───────────────────────────────────────────────

    /** Ids des pistes jouées dans cette session (ordre chronologique). */
    private val sessionHistory = mutableListOf<Long>()

    /** Vecteur de contexte de session (moyenne exponentielle pondérée). */
    private var sessionContext: SongFeatures? = null

    /** File pré-calculée (pistes qui seront jouées après la courante). */
    private val sessionQueue = mutableListOf<Song>()

    private var djActivatedThisSession = false
    private var _lastKnownAnalyzedCount = 0

    // ── API publique ──────────────────────────────────────────────────

    fun resetSession() {
        sessionHistory.clear()
        sessionContext = null
        sessionQueue.clear()
        djActivatedThisSession = false
        Timber.d("SmartShuffleEngine : session réinitialisée")
    }

    /**
     * Enregistre une piste jouée et met à jour le contexte de session.
     * Appelé par PlayerViewModel à chaque changement de piste.
     */
    suspend fun recordPlayed(song: Song) = withContext(Dispatchers.IO) {
        if (sessionHistory.contains(song.id)) return@withContext
        sessionHistory.add(song.id)
        val features = featuresRepository.getFeatures(song.id) ?: return@withContext
        sessionContext = mergeContext(sessionContext, features, alpha = 0.25f)
        Timber.d("Session context mis à jour — ${sessionHistory.size} pistes jouées")
    }

    /**
     * Calcule la file initiale depuis [seed].
     * Analyse TOUTE la bibliothèque avec veto MFCC + rhythm fingerprint.
     * Retourne SESSION_QUEUE_SIZE pistes (sans seed).
     */
    suspend fun buildInitialQueue(
        seed    : Song,
        allSongs: List<Song>,
    ): List<Song> = withContext(Dispatchers.Default) {

        val seedFeatures = featuresRepository.getFeatures(seed.id)
        if (seedFeatures == null) {
            Timber.w("SmartShuffleEngine : seed non analysée — fallback aléatoire")
            return@withContext allSongs.filter { it.id != seed.id }.shuffled().take(SESSION_QUEUE_SIZE)
        }

        // Contexte initial = seed (ou session context si déjà actif)
        val ctx = sessionContext ?: seedFeatures

        val result = computeNextSongs(
            seedFeatures = seedFeatures,
            contextFeatures = ctx,
            allSongs     = allSongs,
            excludeIds   = setOf(seed.id) + sessionHistory.toSet(),
            count        = SESSION_QUEUE_SIZE,
        )

        // sessionQueue reste vide — tout va dans QueueManager
        sessionQueue.clear()

        if (!djActivatedThisSession && result.isNotEmpty()) {
            djActivatedThisSession = true
            _events.value = SmartShuffleEvent.DjActivated
        }

        Timber.i("DJ buildInitialQueue : ${result.size}/${SESSION_QUEUE_SIZE} pistes calculées depuis '${seed.title}'")
        result
    }

    /**
     * Ajoute 1 piste en fin de file (refill automatique).
     * Appelé par PlayerViewModel quand il reste < REFILL_THRESHOLD pistes.
     */
    suspend fun refillQueue(allSongs: List<Song>, currentId: Long): Song? =
        withContext(Dispatchers.Default) {
            val ctx = sessionContext
                ?: featuresRepository.getFeatures(currentId)
                ?: return@withContext null

            val currentFeatures = featuresRepository.getFeatures(currentId) ?: ctx

            val excludeIds = (sessionQueue.map { it.id } + sessionHistory + currentId).toSet()

            val next = computeNextSongs(
                seedFeatures    = currentFeatures,
                contextFeatures = ctx,
                allSongs        = allSongs,
                excludeIds      = excludeIds,
                count           = 1,
            ).firstOrNull()

            if (next != null) {
                sessionQueue.add(next)
                Timber.d("DJ refill : '${next.title}' ajouté")
            } else {
                Timber.w("DJ refill : aucun candidat valide trouvé (seuil trop élevé?)")
            }

            next
        }

    fun popNextFromQueue(): Song? =
        if (sessionQueue.isNotEmpty()) sessionQueue.removeAt(0) else null

    fun peekSessionQueue(): List<Song> = sessionQueue.toList()

    // ── Algorithme principal ──────────────────────────────────────────

    /**
     * Nearest-neighbor greedy avec look-ahead, veto MFCC, ancrage de session fort.
     *
     * Pour chaque étape :
     *   1. Évalue TOUS les candidats disponibles (bibliothèque entière - exclusions)
     *   2. Score = 0.65×sim(piste_courante, candidat) + 0.35×sim(contexte_session, candidat)
     *      - Les deux sont filtrés par veto MFCC dans SimilarityCalculator.similarity()
     *   3. Filtre par MIN_SCORE_THRESHOLD (0.62)
     *   4. Parmi les LOOKAHEAD_TOP_N meilleurs : choisit celui dont le meilleur
     *      successeur parmi LOOKAHEAD_SUCCESSORS candidats a le score le plus élevé
     *   5. Si aucun successeur > MIN_SUCCESSOR_SCORE → candidat suivant du top-N
     *   6. Pénalise historique session + historique global
     */
    private suspend fun computeNextSongs(
        seedFeatures    : SongFeatures,
        contextFeatures : SongFeatures,
        allSongs        : List<Song>,
        excludeIds      : Set<Long>,
        count           : Int,
    ): List<Song> = withContext(Dispatchers.Default) {

        val weights   = shuffleWeights.toCalculatorWeights()
        val aiWeights = shuffleWeights.toAiCalculatorWeights()
        val effnetVeto = shuffleWeights.effnetHardVeto
        val aiTrust = shuffleWeights.aiTrust

        val candidates = allSongs.filter { it.id !in excludeIds }
        if (candidates.isEmpty()) return@withContext emptyList()

        // Charge toutes les features en une seule requête
        val allFeatures: Map<Long, SongFeatures> = featuresRepository
            .getFeaturesForSongs(candidates.map { it.id })
            .associateBy { it.songId }

        // Historique global
        val globalPlayCounts = historyRepository
            .getTopSongIds(limit = 500)
            .associateBy({ it.songId }, { it.playCount })
        val maxPlayCount = globalPlayCounts.values.maxOrNull()?.toFloat() ?: 1f

        val result    = mutableListOf<Song>()
        var curSeed   = seedFeatures
        val usedIds   = excludeIds.toMutableSet()

        repeat(count) { step ->
            val snapshot    = curSeed
            val ctxSnapshot = contextFeatures

            // Score chaque candidat
            val scored = candidates
                .filter { it.id !in usedIds }
                .mapNotNull { candidate ->
                    val f: SongFeatures = allFeatures[candidate.id] ?: return@mapNotNull null

                    // Similarité avec la piste courante (pondérée 35%)
                    val simCurrent = SimilarityCalculator.bestSimilarity(snapshot, f, ctxSnapshot, weights, aiWeights, effnetVeto, aiTrust)
                    if (simCurrent == 0f) return@mapNotNull null  // Veto MFCC déclenché

                    // Similarité avec le contexte de session (pondérée 65%)
                    val simContext = SimilarityCalculator.bestSimilarity(ctxSnapshot, f, ctxSnapshot, weights, aiWeights, effnetVeto, aiTrust)
                    if (simContext == 0f) return@mapNotNull null  // Veto contexte déclenché

                    // Score combiné : ancrage fort sur la session
                    val baseScore = simCurrent * 0.35f + simContext * 0.65f

                    // Filtre dur : en dessous du seuil = jamais proposé
                    if (baseScore < MIN_SCORE_THRESHOLD) return@mapNotNull null

                    // Pénalité session : pistes récentes fortement pénalisées
                    val sessionIdx = sessionHistory.indexOf(candidate.id)
                    val sessionPenalty = when {
                        sessionIdx < 0 -> 0f  // pas dans l'historique = pas de pénalité
                        sessionHistory.size - sessionIdx <= RECENT_SESSION_WINDOW ->
                            RECENT_SESSION_PENALTY  // récent = quasi-bloqué
                        else -> OLDER_SESSION_PENALTY  // ancien = pénalité partielle
                    }

                    // Pénalité historique global (légère)
                    val plays = globalPlayCounts[candidate.id] ?: 0
                    val histPenalty = if (maxPlayCount > 0)
                        HISTORY_PENALTY_WEIGHT * (ln(plays + 1f) / ln(maxPlayCount + 1f))
                    else 0f

                    val finalScore = (baseScore - sessionPenalty - histPenalty).coerceIn(0f, 1f)
                    if (finalScore <= 0f) return@mapNotNull null

                    candidate to finalScore
                }
                .sortedByDescending { it.second }

            if (scored.isEmpty()) {
                Timber.w("DJ step $step : aucun candidat valide (seuil=$MIN_SCORE_THRESHOLD)")
                return@repeat
            }

            // Look-ahead : parmi les LOOKAHEAD_TOP_N meilleurs, choisit
            // celui dont le meilleur successeur est le plus solide
            val topN = scored.take(LOOKAHEAD_TOP_N)

            // Look-ahead : cherche le candidat dont le meilleur successeur est viable
            val lookaheadWinner: Song? = topN.firstOrNull { (candidate, _) ->
                val candF = allFeatures[candidate.id] ?: return@firstOrNull false
                val bestSuccessorScore = candidates
                    .filter { it.id !in usedIds && it.id != candidate.id }
                    .shuffled()
                    .take(LOOKAHEAD_SUCCESSORS)
                    .mapNotNull { next ->
                        val nextF: SongFeatures = allFeatures[next.id] ?: return@mapNotNull null
                        val s = SimilarityCalculator.bestSimilarity(candF, nextF, ctxSnapshot, weights, aiWeights, effnetVeto, aiTrust)
                        if (s == 0f) null else s
                    }
                    .maxOrNull() ?: 0f
                bestSuccessorScore >= MIN_SUCCESSOR_SCORE
            }?.first

            // Fallback garanti non-null : premier du classement si look-ahead échoue
            val chosen: Song = lookaheadWinner ?: topN.first().first

            result.add(chosen)
            usedIds.add(chosen.id)

            // Met à jour la seed pour l'étape suivante
            val nextF = allFeatures[chosen.id]
            if (nextF != null) curSeed = nextF
        }

        Timber.i("DJ computeNextSongs : ${result.size}/$count pistes (seuil=$MIN_SCORE_THRESHOLD)")
        result
    }

    // ── Contexte de session ───────────────────────────────────────────

    /**
     * Moyenne exponentielle pondérée des features de session.
     * [alpha] = poids de la nouvelle piste (0.25 = mémoire longue de 4 pistes).
     * Plus alpha est petit, plus la session "résiste" aux changements.
     */
    private fun mergeContext(existing: SongFeatures?, new_: SongFeatures, alpha: Float): SongFeatures {
        if (existing == null) return new_
        val β = 1f - alpha

        return new_.copy(
            bpm              = existing.bpm              * β + new_.bpm              * alpha,
            energyRms        = existing.energyRms        * β + new_.energyRms        * alpha,
            spectralCentroid = existing.spectralCentroid * β + new_.spectralCentroid * alpha,
            spectralRolloff  = existing.spectralRolloff  * β + new_.spectralRolloff  * alpha,
            spectralFlux     = existing.spectralFlux     * β + new_.spectralFlux     * alpha,
            zeroCrossingRate = existing.zeroCrossingRate * β + new_.zeroCrossingRate * alpha,
            harmonicRatio    = existing.harmonicRatio    * β + new_.harmonicRatio    * alpha,
            loudnessLufs     = existing.loudnessLufs     * β + new_.loudnessLufs     * alpha,
            valence          = existing.valence          * β + new_.valence          * alpha,
            arousal          = existing.arousal          * β + new_.arousal          * alpha,
            chromaVariance   = existing.chromaVariance   * β + new_.chromaVariance   * alpha,
            tempoConfidence  = existing.tempoConfidence  * β + new_.tempoConfidence  * alpha,
            mfcc             = FloatArray(SongFeatures.MFCC_SIZE) { i ->
                existing.mfcc[i] * β + (new_.mfcc.getOrElse(i) { 0f }) * alpha
            },
            chromaMean       = FloatArray(SongFeatures.CHROMA_SIZE) { i ->
                existing.chromaMean[i] * β + (new_.chromaMean.getOrElse(i) { 0f }) * alpha
            },
        )
    }

    // ── Notifications ─────────────────────────────────────────────────

    fun notifySmartShuffleReady() {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val localized = LocaleManager.wrap(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(NOTIF_CHANNEL_ID, localized.getString(R.string.notification_channel_shuffle_name), NotificationManager.IMPORTANCE_LOW)
                    .apply { description = localized.getString(R.string.notification_channel_shuffle_desc) }
            )
        }
        // Habillage commun (icône « Fo », couleur de marque, icône de l'application) : plus d'icône « shuffle » à part.
        val readyBuilder = NotificationCompat.Builder(context, NOTIF_CHANNEL_ID)
            .setContentTitle(localized.getString(R.string.notification_shuffle_ready_title))
            .setContentText(localized.getString(R.string.notification_shuffle_ready_text))
            .setPriority(NotificationCompat.PRIORITY_LOW).setAutoCancel(true)
        NotificationBranding.apply(readyBuilder, context)
        nm.notify(NOTIF_ID_READY, readyBuilder.build())
        _events.value = SmartShuffleEvent.Ready
    }

    suspend fun isReady(): Boolean = withContext(Dispatchers.IO) {
        featuresRepository.getAllFeatures().size >= MIN_ANALYZED_THRESHOLD
    }

    suspend fun checkReadinessAndNotify() = withContext(Dispatchers.IO) {
        val count = featuresRepository.getAllFeatures().size
        if (count >= MIN_ANALYZED_THRESHOLD && _lastKnownAnalyzedCount < MIN_ANALYZED_THRESHOLD) {
            _events.value = SmartShuffleEvent.Ready
        }
        _lastKnownAnalyzedCount = count
    }
}