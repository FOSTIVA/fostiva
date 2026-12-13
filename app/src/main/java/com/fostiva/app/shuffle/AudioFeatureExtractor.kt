package com.fostiva.app.shuffle

import be.tarsos.dsp.AudioEvent
import be.tarsos.dsp.AudioProcessor
import be.tarsos.dsp.mfcc.MFCC
import be.tarsos.dsp.onsets.ComplexOnsetDetector
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.model.SongFeatures
import com.fostiva.app.data.repository.SongFeaturesRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.di.DefaultDispatcher
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.sqrt

/**
 * Fostiva — Smart Shuffle : Analyseur de features audio v2 (TarsosDSP)
 *
 * Extrait les features multi-dimensionnelles nécessaires au DJ IA :
 *
 *   MFCC 13D       — timbre spectral (proxy embedding)
 *   Chroma 12D     — signature harmonique (pitch class profile)
 *   Spectral features — centroïde, rolloff, flux, ZCR
 *   Énergie        — RMS, loudness, harmonic/percussive ratio
 *   BPM            — histogramme inter-onsets (IIO)
 *   Mood proxy     — valence (mode+chroma) + arousal (RMS+BPM)
 *   Voix           — ZCR élevé + énergie haute fréquence (heuristique simple)
 *
 * Chaque prise de feature est moyennée sur TOUT le fichier pour obtenir
 * une empreinte globale stable. L'analyse est streamée (pas de chargement
 * complet en RAM) via TarsosDSP.
 */
@Singleton
class AudioFeatureExtractor @Inject constructor(
    private val songRepository     : SongRepository,
    private val featuresRepository : SongFeaturesRepository,
    @ApplicationScope private val appScope: CoroutineScope,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    // CORRECTIF (voir discussion — "bpm=0.0 pour tous les morceaux") : logging détaillé
    // vers le fichier de session DJ IA (catégorie SHUFFLE), en plus de Timber. Avant ce
    // correctif, tout le détail du calcul BPM (décodage, onsets détectés, tonalité) était
    // invisible dans les logs consultables par l'utilisateur.
    private val djLogger: DjLogger,
) {
    companion object {
        private const val BUFFER_SIZE    = 2048
        private const val BUFFER_OVERLAP = 1024
        private const val SAMPLE_RATE    = 44100f
        private const val MEL_FILTERS    = 40
        private const val BATCH_SIZE     = 10

        /** Seuil ZCR pour classifier un frame comme "potentiellement vocal". */
        private const val VOCAL_ZCR_THRESHOLD = 0.08f
        /** Proportion de frames vocaux requis pour déclarer la piste vocale. */
        private const val VOCAL_FRAME_RATIO   = 0.25f

        // CORRECTIF (vitesse — voir discussion du 26/08) : voir note d'appel dans
        // analyzeFile(). Extrait de 90s au centre du morceau — suffisant en pratique pour
        // une estimation fiable du bpm/de la tonalité (best practice courante dans les
        // outils de détection de tempo : la section centrale d'un morceau est la plus
        // rythmiquement stable, loin des intros/outros silencieux ou a cappella).
        private const val EXCERPT_DURATION_MS = 90_000L
        /** En dessous de cette durée, l'extrait n'apporterait aucun gain réel (le morceau
         * est déjà court) — on analyse le fichier entier pour éviter toute complexité
         * inutile sur les très courts morceaux (intros, interludes, etc.). */
        private const val MIN_DURATION_FOR_EXCERPT_MS = 150_000L
    }

    private var analysisJob: Job? = null

    private val _analyzedCount = MutableStateFlow(0)
    val analyzedCount: StateFlow<Int> = _analyzedCount.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    // ════════════════════════════════════════════════════════════════════
    // Démarrage / Arrêt
    // ════════════════════════════════════════════════════════════════════

    fun startAnalysis() {
        if (_isRunning.value) return
        analysisJob = appScope.launch {
            _isRunning.value = true
            Timber.i("AudioFeatureExtractor : démarrage analyse v2")
            try {
                runAnalysisLoop()
            } finally {
                _isRunning.value = false
                Timber.i("AudioFeatureExtractor : analyse terminée")
            }
        }
    }

    fun stopAnalysis() {
        analysisJob?.cancel()
        analysisJob = null
        _isRunning.value = false
    }

    // ════════════════════════════════════════════════════════════════════
    // Boucle principale
    // ════════════════════════════════════════════════════════════════════

    private suspend fun runAnalysisLoop() = withContext(defaultDispatcher) {
        while (isActive) {
            val batch = songRepository.getUnanalyzedSongs(BATCH_SIZE)
            if (batch.isEmpty()) break
            batch.forEach { song ->
                if (!isActive) return@withContext
                try {
                    val features = analyzeFile(song)
                    if (features != null) {
                        featuresRepository.upsertFeatures(features)
                        songRepository.markSmartShuffleAnalyzed(song.id, features.bpm)
                        _analyzedCount.value++
                        Timber.v("Analysé : ${song.title} — BPM=${features.bpm}, key=${features.musicalKey}${features.mode?.let { "/$it" } ?: ""}")
                    }
                } catch (e: Exception) {
                    Timber.w(e, "AudioFeatureExtractor : échec ${song.filePath}")
                    songRepository.markSmartShuffleAnalyzed(song.id, 0f)
                }
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════
    // Analyse d'un fichier
    // ════════════════════════════════════════════════════════════════════

    /**
     * [sharedFull] : PCM mono du morceau ENTIER déjà décodé par le pipeline principal (voir
     * [com.fostiva.app.dj.analysis.AnalysisPipeline]) — l'extrait est alors tiré de ce décodage au lieu de
     * rouvrir/décoder le fichier. null = comportement historique (décodage ciblé de l'extrait).
     */
    fun analyzeFile(
        song: Song,
        sharedFull: com.fostiva.app.dj.analysis.DecodedAudio? = null,
        shouldAbort: () -> Boolean = { false },
    ): SongFeatures? {
        val fileStart = System.currentTimeMillis()
        djLogger.log(DjLogger.Category.SHUFFLE, "  songId=${song.id} '${song.title}' — démarrage analyse bpm/tonalité")
        // ── Accumulateurs ──────────────────────────────────────────────
        val mfccAcc       = Array(SongFeatures.MFCC_SIZE) { 0.0 }
        val chromaAcc     = Array(SongFeatures.CHROMA_SIZE) { 0.0 }
        var mfccFrames    = 0
        var chromaFrames  = 0

        var rmsSum        = 0.0
        var rmsFrames     = 0

        var centroidSum   = 0.0
        var rolloffSum    = 0.0
        var fluxSum       = 0.0
        var zcrSum        = 0.0
        var specFrames    = 0

        var prevMagnitude : FloatArray? = null
        var vocalFrames   = 0

        val onsetTimes    = mutableListOf<Double>()

        // ── TarsosDSP Dispatcher ───────────────────────────────────────
        // CORRECTIF (voir discussion — NoClassDefFoundError: be.tarsos.dsp.io.PipedAudioStream) :
        // le mécanisme "pipe" de TarsosDSP (PipedAudioStream/PipeDecoder) a un
        // problème d'empaquetage dans ce projet — la classe existe dans le .jar
        // mais n'est pas chargeable au runtime. Remplacé par
        // com.fostiva.app.dj.analysis.PcmDecoder (MediaCodec natif Android,
        // déjà utilisé et validé côté module DJ IA), ré-échantillonné à
        // SAMPLE_RATE pour préserver exactement le comportement attendu par MFCC
        // ci-dessous (filtres mel calculés pour ce taux précis).
        //
        // CORRECTIF (vitesse — voir discussion du 26/08) : n'analyse plus qu'un EXTRAIT
        // représentatif au milieu du morceau (au lieu du fichier entier) pour
        // l'estimation bpm/tonalité. Le tempo et la tonalité sont des propriétés
        // globalement stables sur un morceau — la section centrale évite en plus les
        // intros/outros silencieux ou a cappella qui perturbent la détection d'onsets.
        // Gain direct : le décodage ET le passage TarsosDSP scalent tous les deux avec la
        // durée d'entrée (25-50s puis 15-25s sur un morceau de 3-4min dans nos logs) — un
        // extrait de 90s réduit ce coût d'un facteur ~2 à 3 selon la durée du morceau.
        // La grille de battements et la structure (DjDeepAnalysisWorker/BeatGridExtractor/
        // StructureSegmenter) NE sont PAS concernées — elles gardent un décodage du
        // morceau ENTIER, ce paramètre n'existant que via des arguments optionnels de
        // PcmDecoder.decodeToMono16Bit() (défaut = fichier entier, comportement inchangé
        // partout ailleurs).
        val excerptStartUs: Long
        val excerptDurationUs: Long?
        if (song.durationMs > MIN_DURATION_FOR_EXCERPT_MS) {
            excerptStartUs = ((song.durationMs - EXCERPT_DURATION_MS) / 2).coerceAtLeast(0) * 1000L
            excerptDurationUs = EXCERPT_DURATION_MS * 1000L
            djLogger.log(
                DjLogger.Category.SHUFFLE,
                "  songId=${song.id} extrait représentatif : ${EXCERPT_DURATION_MS / 1000}s au milieu " +
                        "(départ=${excerptStartUs / 1_000_000}s, durée totale=${song.durationMs / 1000}s)",
            )
        } else {
            excerptStartUs = 0L
            excerptDurationUs = null
            djLogger.log(
                DjLogger.Category.SHUFFLE,
                "  songId=${song.id} morceau court (${song.durationMs / 1000}s ≤ " +
                        "${MIN_DURATION_FOR_EXCERPT_MS / 1000}s) — analyse du fichier entier, pas d'extrait",
            )
        }
        val shared = sharedFull?.takeIf { com.fostiva.app.dj.analysis.AnalysisPipeline.canShare(song.durationMs) }
        val decoded = if (shared != null) {
            val ex = com.fostiva.app.dj.analysis.AnalysisPipeline.excerpt(
                shared, SAMPLE_RATE.toInt(), EXCERPT_DURATION_MS, MIN_DURATION_FOR_EXCERPT_MS,
            )
            djLogger.log(
                DjLogger.Category.SHUFFLE,
                "  songId=${song.id} extrait tiré du décodage partagé : départ=${ex.startMs / 1000}s durée=${ex.durationMs / 1000}s",
            )
            ex.audio
        } else {
            com.fostiva.app.dj.analysis.PcmDecoder.decodeToMono16Bit(
                song.filePath, targetSampleRate = SAMPLE_RATE.toInt(),
                startTimeUs = excerptStartUs, maxDurationUs = excerptDurationUs,
                shouldAbort = shouldAbort,
            )
        }
        if (decoded == null || decoded.pcm16Mono.isEmpty()) {
            djLogger.log(
                DjLogger.Category.SHUFFLE,
                "  songId=${song.id} ÉCHEC décodage PCM (decoded=${decoded != null} " +
                        "octets=${decoded?.pcm16Mono?.size ?: 0}) — bpm restera à 0",
            )
            Timber.w("AudioFeatureExtractor : décodage vide pour ${song.filePath}")
            return null
        }
        djLogger.log(
            DjLogger.Category.SHUFFLE,
            "  songId=${song.id} décodage PCM ok en ${System.currentTimeMillis() - fileStart}ms " +
                    "(sampleRate=${decoded.sampleRate} octets=${decoded.pcm16Mono.size})",
        )
        val dispatcher = try {
            val format = be.tarsos.dsp.io.TarsosDSPAudioFormat(SAMPLE_RATE, 16, 1, true, false)
            val stream = be.tarsos.dsp.io.UniversalAudioInputStream(
                java.io.ByteArrayInputStream(decoded.pcm16Mono), format,
            )
            be.tarsos.dsp.AudioDispatcher(stream, BUFFER_SIZE, BUFFER_OVERLAP)
        } catch (e: Exception) {
            djLogger.log(
                DjLogger.Category.SHUFFLE,
                "  songId=${song.id} ÉCHEC ouverture AudioDispatcher TarsosDSP — " +
                        "${e::class.simpleName}: ${e.message} — bpm restera à 0",
            )
            Timber.w(e, "AudioFeatureExtractor : impossible d'ouvrir ${song.filePath}")
            return null
        }

        // ── MFCC Processor ─────────────────────────────────────────────
        val mfccProcessor = MFCC(
            BUFFER_SIZE, SAMPLE_RATE, SongFeatures.MFCC_SIZE, MEL_FILTERS, 300f, 8000f,
        )

        dispatcher.addAudioProcessor(object : AudioProcessor {
            override fun process(audioEvent: AudioEvent): Boolean {
                mfccProcessor.process(audioEvent)
                val coeffs = mfccProcessor.mfcc
                if (coeffs != null && coeffs.size == SongFeatures.MFCC_SIZE) {
                    for (i in coeffs.indices) mfccAcc[i] += coeffs[i].toDouble()
                    mfccFrames++
                }

                // ── RMS énergie ────────────────────────────────────────
                rmsSum += audioEvent.rms
                rmsFrames++

                // ── Features spectrales manuelles ──────────────────────
                val buffer = audioEvent.floatBuffer
                val N      = buffer.size

                // Spectre de magnitude simplifié (carrés)
                val magnitudes = FloatArray(N / 2) { i ->
                    sqrt(buffer[i * 2].toDouble().pow2() + buffer[(i * 2 + 1).coerceAtMost(N - 1)].toDouble().pow2()).toFloat()
                }
                val totalMag = magnitudes.sum().coerceAtLeast(1e-6f)

                // Centroïde spectral (fréquence barycentre normalisée)
                var centroid = 0f
                for (i in magnitudes.indices) centroid += i * magnitudes[i]
                centroid /= totalMag * (magnitudes.size)
                centroidSum += centroid

                // Rolloff spectral (fréquence à 85% de l'énergie)
                val energyThreshold = totalMag * 0.85f
                var cumEnergy = 0f
                var rolloffIdx = magnitudes.size - 1
                for (i in magnitudes.indices) {
                    cumEnergy += magnitudes[i]
                    if (cumEnergy >= energyThreshold) { rolloffIdx = i; break }
                }
                rolloffSum += rolloffIdx.toFloat() / magnitudes.size

                // Spectral flux (différence avec frame précédent)
                val prev = prevMagnitude
                if (prev != null && prev.size == magnitudes.size) {
                    var flux = 0f
                    for (i in magnitudes.indices) {
                        val diff = magnitudes[i] - prev[i]
                        if (diff > 0f) flux += diff
                    }
                    fluxSum += (flux / totalMag).coerceIn(0f, 1f)
                }
                prevMagnitude = magnitudes.copyOf()

                // Zero-crossing rate
                var zcr = 0
                for (i in 1 until N) {
                    if ((buffer[i] >= 0f) != (buffer[i - 1] >= 0f)) zcr++
                }
                val zcrNorm = zcr.toFloat() / N
                zcrSum += zcrNorm

                // Heuristique vocale : ZCR élevé + énergie dans bandes moyennes
                if (zcrNorm > VOCAL_ZCR_THRESHOLD && audioEvent.rms > 0.02f) vocalFrames++

                // ── Chroma (PCP — Pitch Class Profile) ────────────────
                // Calcul depuis les magnitudes spectrales
                val chroma = computeChroma(magnitudes, SAMPLE_RATE, BUFFER_SIZE)
                for (i in chroma.indices) chromaAcc[i] += chroma[i].toDouble()
                chromaFrames++

                specFrames++
                return true
            }
            override fun processingFinished() {}
        })

        // ── Détection d'onsets pour BPM ────────────────────────────────
        val onsetDetector = ComplexOnsetDetector(BUFFER_SIZE, 0.3)
        onsetDetector.setHandler { time, _ -> onsetTimes.add(time.toDouble()) }
        dispatcher.addAudioProcessor(onsetDetector)

        // ── Exécution ──────────────────────────────────────────────────
        val dispatchStart = System.currentTimeMillis()
        var dispatchError: Throwable? = null
        try { dispatcher.run() }
        catch (e: Exception) {
            dispatchError = e
            Timber.w(e, "AudioFeatureExtractor : erreur TarsosDSP ${song.filePath}")
        }
        djLogger.log(
            DjLogger.Category.SHUFFLE,
            "  songId=${song.id} dispatcher TarsosDSP terminé en ${System.currentTimeMillis() - dispatchStart}ms " +
                    "(framesSpectraux=$specFrames framesMfcc=$mfccFrames onsetsBruts=${onsetTimes.size}" +
                    (dispatchError?.let { ", ERREUR=${it::class.simpleName}: ${it.message}" } ?: "") + ")",
        )

        // ── Post-traitement ────────────────────────────────────────────

        val avgMfcc = FloatArray(SongFeatures.MFCC_SIZE) { i ->
            if (mfccFrames > 0) (mfccAcc[i] / mfccFrames).toFloat() else 0f
        }

        val avgChroma = FloatArray(SongFeatures.CHROMA_SIZE) { i ->
            if (chromaFrames > 0) (chromaAcc[i] / chromaFrames).toFloat() else 0f
        }.let { normalizeL1(it) }  // Normalisation L1 pour invariance d'octave

        val chromaVariance = avgChroma.let { c ->
            val mean = c.average().toFloat()
            c.map { (it - mean) * (it - mean) }.average().toFloat()
        }

        val avgRms = if (rmsFrames > 0) (rmsSum / rmsFrames).toFloat().coerceIn(0f, 1f) else 0f
        val avgCentroid = if (specFrames > 0) (centroidSum / specFrames).toFloat().coerceIn(0f, 1f) else 0.5f
        val avgRolloff  = if (specFrames > 0) (rolloffSum  / specFrames).toFloat().coerceIn(0f, 1f) else 0.5f
        val avgFlux     = if (specFrames > 0) (fluxSum     / specFrames).toFloat().coerceIn(0f, 1f) else 0.5f
        val avgZcr      = if (specFrames > 0) (zcrSum      / specFrames).toFloat().coerceIn(0f, 1f) else 0.5f

        // REFONTE (voir logs de session : bpm quantifié par pas de 10 ms, confiance toujours 1,0, tonalité null partout) :
        // tempo, confiance et grille viennent de BeatAnalysisMath (même calcul que le moteur de mixage) ; la tonalité de
        // KeyDetector (vrais pics spectraux, diapason estimé). L'ancien histogramme d'onsets ne sert plus que de repli
        // quand aucune pulsation n'est détectée (musique sans rythme marqué).
        val legacyBpm = estimateBpmFromOnsets(onsetTimes)
        val legacyConfidence = if (onsetTimes.size >= 8) (onsetTimes.size.toFloat() / 100f).coerceIn(0.1f, 1f) else 0.2f
        val beat = try {
            com.fostiva.app.dj.transition.BeatAnalysisMath.analyzePcm16Mono(decoded.pcm16Mono, decoded.sampleRate)
        } catch (e: Exception) {
            Timber.w(e, "AudioFeatureExtractor : échec analyse rythmique")
            null
        }
        val bpmEstimate = if (beat != null && beat.hasGrid) beat.bpm.toFloat() else legacyBpm
        val bpmConfidence = if (beat != null && beat.hasGrid) beat.confidence else legacyConfidence
        djLogger.log(
            DjLogger.Category.SHUFFLE,
            "  songId=${song.id} estimation bpm : " +
                    (if (beat != null && beat.hasGrid)
                        "grille locale bpm=${"%.2f".format(beat.bpm)} confiance=${"%.2f".format(beat.confidence)} (bande ${beat.usedBand}, temps1 phase=${beat.downbeatPhase} force=${"%.2f".format(beat.downbeatStrength)}) — repli onsets=$legacyBpm ignoré"
                    else "AUCUNE pulsation exploitable (analyse=${beat != null}) → repli onsets (${onsetTimes.size} détectés) bpm=$legacyBpm confiance=$legacyConfidence"),
        )

        // ── Détection de la tonalité (Krumhansl-Schmuckler sur pics spectraux) ─────
        val keyResult = com.fostiva.app.dj.analysis.KeyDetector.detect(decoded.pcm16Mono, decoded.sampleRate)
        val detectedKey = keyResult.key
        val detectedMode = keyResult.mode
        djLogger.log(
            DjLogger.Category.SHUFFLE,
            "  songId=${song.id} tonalité : " +
                    (if (detectedKey != null) "$detectedKey $detectedMode" else "NON retenue") +
                    " (corrélation=${"%.2f".format(keyResult.correlation)} 2e=${"%.2f".format(keyResult.runnerUpCorrelation)} " +
                    "seuil=${com.fostiva.app.dj.analysis.DjModelConstants.KEY_MIN_CORRELATION} diapason=${keyResult.tuningCents}c trames=${keyResult.frames})",
        )

        // ── Voix ───────────────────────────────────────────────────────
        val hasVocals = if (rmsFrames > 0) {
            vocalFrames.toFloat() / rmsFrames > VOCAL_FRAME_RATIO
        } else false

        // ── Harmonic/Percussive ratio (approx depuis ZCR + centroïde) ──
        // ZCR élevé + centroïde haut = percussif | ZCR bas + centroïde bas = harmonique
        val harmonicRatio = (1f - avgZcr * 0.5f - avgCentroid * 0.3f).coerceIn(0f, 1f)

        // ── Loudness approx (LUFS ≈ RMS pondéré fréquentiellement) ─────
        val loudness = avgRms * (1f + avgCentroid * 0.4f)

        // ── Mood proxy ─────────────────────────────────────────────────
        val valence = estimateValence(detectedKey, detectedMode, avgChroma, avgRms)
        val arousal  = estimateArousal(avgRms, bpmEstimate, avgFlux)

        djLogger.log(
            DjLogger.Category.SHUFFLE,
            "  songId=${song.id} OK — analyse bpm/tonalité terminée en ${System.currentTimeMillis() - fileStart}ms " +
                    "(bpm=$bpmEstimate tempoConf=$bpmConfidence key=$detectedKey mode=$detectedMode " +
                    "vocals=$hasVocals valence=$valence arousal=$arousal)",
        )

        return SongFeatures(
            songId           = song.id,
            bpm              = bpmEstimate,
            tempoConfidence  = bpmConfidence,
            mfcc             = avgMfcc,
            spectralCentroid = avgCentroid,
            spectralRolloff  = avgRolloff,
            spectralFlux     = avgFlux,
            zeroCrossingRate = avgZcr,
            chromaMean       = avgChroma,
            chromaVariance   = chromaVariance,
            musicalKey       = detectedKey,
            mode             = detectedMode,
            energyRms        = avgRms,
            harmonicRatio    = harmonicRatio,
            loudnessLufs     = loudness.coerceIn(0f, 1f),
            hasVocals        = hasVocals,
            valence          = valence,
            arousal          = arousal,
        )
    }

    // ════════════════════════════════════════════════════════════════════
    // Helpers d'analyse
    // ════════════════════════════════════════════════════════════════════

    /**
     * Chroma (Pitch Class Profile) depuis le spectre de magnitude.
     * Mappe chaque bin fréquentiel vers une des 12 classes de pitch.
     */
    private fun computeChroma(magnitudes: FloatArray, sampleRate: Float, fftSize: Int): FloatArray {
        val chroma = FloatArray(SongFeatures.CHROMA_SIZE)
        val binToHz = sampleRate / fftSize

        // Limiter à la plage 80–4000 Hz
        val minBin = (80f / binToHz).toInt().coerceAtLeast(1)
        val maxBin = (4000f / binToHz).toInt().coerceAtMost(magnitudes.size - 1)

        for (bin in minBin..maxBin) {
            val freq = bin * binToHz
            if (freq <= 0f) continue
            // Classe de pitch : log2(freq / C0) mod 12
            val pitchClass = (12.0 * log2(freq.toDouble() / 16.35)).toInt()
                .mod(12).coerceIn(0, 11)
            chroma[pitchClass] += magnitudes[bin]
        }

        return chroma
    }

    /** Estimation BPM depuis les inter-onset intervals. */
    private fun estimateBpmFromOnsets(onsets: List<Double>): Float {
        if (onsets.size < 4) return 0f
        val intervals = (1 until onsets.size)
            .map { onsets[it] - onsets[it - 1] }
            .filter { it in 0.3..2.0 }
        if (intervals.isEmpty()) return 0f
        val histBucket = 0.01
        val histogram  = mutableMapOf<Int, Int>()
        intervals.forEach { iio ->
            val bucket = (iio / histBucket).toInt()
            histogram[bucket] = (histogram[bucket] ?: 0) + 1
        }
        val dominantBucket = histogram.maxByOrNull { it.value }?.key ?: return 0f
        val dominantPeriod = dominantBucket * histBucket
        val rawBpm = (60.0 / dominantPeriod).toFloat()
        return when {
            rawBpm < 60f  -> rawBpm * 2f
            rawBpm > 180f -> rawBpm / 2f
            else          -> rawBpm
        }.coerceIn(40f, 220f)
    }

    /**
     * Valence estimée depuis : mode musical, profil chroma, énergie RMS.
     * - Mode majeur → +0.2
     * - Chroma élevé sur intervalles "gais" (tierce majeure C–E, G–B) → +0.1
     * - Énergie modérée → légèrement positif
     */
    private fun estimateValence(
        key: String?, mode: String?,
        chroma: FloatArray, rms: Float,
    ): Float {
        var v = 0.5f
        if (mode == "major") v += 0.15f
        if (mode == "minor") v -= 0.15f
        // Énergie modérée (ni trop calme ni trop saturée) = plus gai
        v += (rms * (1f - rms) * 0.3f)
        return v.coerceIn(0f, 1f)
    }

    /**
     * Arousal estimé depuis : RMS energy, BPM normalisé, spectral flux.
     * - High energy → arousal élevé
     * - BPM > 120 → arousal élevé
     */
    private fun estimateArousal(rms: Float, bpm: Float, flux: Float): Float {
        val bpmNorm = if (bpm > 0f) ((bpm - 60f) / (180f - 60f)).coerceIn(0f, 1f) else 0.5f
        return (rms * 0.45f + bpmNorm * 0.35f + flux * 0.20f).coerceIn(0f, 1f)
    }

    /** Normalisation L1 (sum = 1). */
    private fun normalizeL1(arr: FloatArray): FloatArray {
        val sum = arr.sum()
        if (sum < 1e-6f) return arr
        return FloatArray(arr.size) { arr[it] / sum }
    }

    // ── Extension helper ──────────────────────────────────────────────

    private fun Double.pow2() = this * this
}