package com.fostiva.app.ai

import be.tarsos.dsp.io.android.AudioDispatcherFactory
import be.tarsos.dsp.util.fft.FFT
import be.tarsos.dsp.util.fft.HannWindow
import timber.log.Timber
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * Fostiva — DJ IA : Mel-spectrogram compatible Essentia (EffNet-Discogs / MusiCNN)
 *
 * ⚠️ IMPORTANT — FIDÉLITÉ AU MODÈLE :
 *   Les modèles EffNet-Discogs et MusiCNN attendent un mel-spectrogram calculé
 *   avec une paramétrisation TRÈS spécifique (algorithme `TensorflowInputMusiCNN`
 *   d'Essentia). Si ces paramètres ne sont pas respectés au bit près, le modèle
 *   tourne sans planter mais produit des embeddings de mauvaise qualité — silencieux
 *   et difficile à détecter. Paramètres utilisés ici (sourcés depuis la documentation
 *   officielle Essentia — mtg.github.io/essentia-labs et essentia.upf.edu) :
 *
 *     sampleRate      = 16000 Hz (mono)
 *     frameSize       = 512
 *     hopSize         = 256
 *     numberBands     = 96
 *     warpingFormula  = "slaneyMel"   (filtres triangulaires, échelle Slaney)
 *     weighting       = "linear"      (spectre en magnitude, pas en puissance)
 *     normalize       = "unit_tri"    (chaque triangle normalisé à aire unité)
 *     compression     = log10(1 + 10000 × mel)   [UnaryOperator shift=1,scale=10000 → log10]
 *     fenêtre         = Hann
 *
 *   Patch d'entrée modèle : EffNet-Discogs = 128 frames, MusiCNN = 187 frames
 *   (voir [AiDjConstants]).
 *
 * ⚠️ VALIDATION RECOMMANDÉE :
 *   Avant de faire confiance aux résultats du DJ IA, compare la sortie de
 *   [computeMelSpectrogram] sur un même fichier avec la version Python de
 *   référence (essentia.standard.TensorflowInputMusiCNN) — voir IA_DJ_SETUP.md,
 *   section "Validation du pipeline". Un écart de fenêtre (Hann vs Hamming),
 *   de normalisation FFT, ou de compression log peut fausser silencieusement
 *   tous les scores de similarité du DJ.
 *
 * Utilise TarsosDSP (déjà une dépendance du projet pour l'analyse maison) pour
 * le décodage audio et la FFT — évite d'ajouter une dépendance DSP supplémentaire.
 */
object MelSpectrogramExtractor {

    const val SAMPLE_RATE   = 16000
    const val FRAME_SIZE    = 512
    const val HOP_SIZE      = 256
    const val NUM_MEL_BANDS = 96

    private const val LOG_SHIFT = 1.0
    private const val LOG_SCALE = 10000.0

    /** Filtres mel Slaney, calculés une seule fois (indépendants du fichier audio). */
    private val melFilterbank: Array<FloatArray> by lazy {
        buildSlaneyMelFilterbank(
            numFilters   = NUM_MEL_BANDS,
            fftSize      = FRAME_SIZE,
            sampleRate   = SAMPLE_RATE,
            minFreqHz    = 0f,
            maxFreqHz    = SAMPLE_RATE / 2f,
        )
    }

    /**
     * Calcule le mel-spectrogram complet d'un fichier audio.
     *
     * @return Liste de frames [NUM_MEL_BANDS] (log-mel), ou null si le fichier
     *         n'a pas pu être décodé. Vide si le fichier est trop court.
     */
    fun computeMelSpectrogram(filePath: String): List<FloatArray>? {
        val overlap = FRAME_SIZE - HOP_SIZE
        val dispatcher = try {
            AudioDispatcherFactory.fromPipe(filePath, SAMPLE_RATE, FRAME_SIZE, overlap)
        } catch (e: Exception) {
            Timber.w(e, "MelSpectrogramExtractor : impossible d'ouvrir $filePath")
            return null
        }

        val fft    = FFT(FRAME_SIZE, HannWindow())
        val frames = mutableListOf<FloatArray>()

        dispatcher.addAudioProcessor(object : be.tarsos.dsp.AudioProcessor {
            override fun process(audioEvent: be.tarsos.dsp.AudioEvent): Boolean {
                val buffer = audioEvent.floatBuffer.copyOf(FRAME_SIZE)

                // FFT en place : TarsosDSP attend un buffer réel de taille FRAME_SIZE,
                // rempli en complexe entrelacé après forwardTransform().
                val fftBuffer = buffer.copyOf(FRAME_SIZE)
                fft.forwardTransform(fftBuffer)

                val magnitudes = FloatArray(FRAME_SIZE / 2 + 1)
                val amplitudes = FloatArray(FRAME_SIZE / 2)
                fft.modulus(fftBuffer, amplitudes)
                amplitudes.copyInto(magnitudes, 0, 0, amplitudes.size)
                // Bin de Nyquist (dernier) approximé à partir de l'avant-dernier —
                // contribution négligeable pour les bandes mel utilisées ici.
                magnitudes[magnitudes.size - 1] = magnitudes[magnitudes.size - 2]

                frames.add(applyMelFilterbankAndCompress(magnitudes))
                return true
            }

            override fun processingFinished() {}
        })

        try {
            dispatcher.run()
        } catch (e: Exception) {
            Timber.w(e, "MelSpectrogramExtractor : erreur pendant l'analyse de $filePath")
            return if (frames.isNotEmpty()) frames else null
        }

        return frames
    }

    /**
     * Découpe une suite de frames mel en patches non-chevauchants de [patchSize]
     * frames, format attendu par les modèles (shape [1,1,patchSize,96]).
     *
     * lastPatchMode = "discard" (comportement par défaut d'Essentia) : la fin
     * de piste plus courte qu'un patch complet est ignorée.
     *
     * NOTE : Essentia utilise un patchHopSize < patchSize en streaming temps réel
     * (chevauchement, taux de prédiction élevé). Ici on fait une analyse offline
     * "toute la piste" avec des patches CONSÉCUTIFS non chevauchants (hop = patchSize)
     * — plus rapide, et le mean-pooling final absorbe la perte de granularité.
     * Si tu veux reproduire exactement le comportement streaming d'Essentia,
     * remplace le pas ci-dessous par un `patchHopSize` plus petit.
     */
    fun patchify(melFrames: List<FloatArray>, patchSize: Int): List<Array<FloatArray>> {
        if (melFrames.size < patchSize) return emptyList()
        val patches = mutableListOf<Array<FloatArray>>()
        var start = 0
        while (start + patchSize <= melFrames.size) {
            patches.add(Array(patchSize) { i -> melFrames[start + i] })
            start += patchSize
        }
        return patches
    }

    // ── Filterbank mel Slaney ────────────────────────────────────────

    private fun hzToMelSlaney(hz: Float): Float {
        // Formule Slaney standard (utilisée par librosa htk=False / Essentia slaneyMel)
        val minLogHz = 1000f
        val minLogMel = 15f
        val logStep = ln(6.4f) / 27f
        return if (hz < minLogHz) hz / (minLogHz / minLogMel)
        else minLogMel + ln(hz / minLogHz) / logStep
    }

    private fun melToHzSlaney(mel: Float): Float {
        val minLogHz = 1000f
        val minLogMel = 15f
        val logStep = ln(6.4f) / 27f
        return if (mel < minLogMel) mel * (minLogHz / minLogMel)
        else minLogHz * kotlin.math.exp(logStep * (mel - minLogMel))
    }

    /**
     * Filtres triangulaires mel, normalisés "unit_tri" (aire unité par triangle) —
     * équivalent de MelBands(weighting='linear', normalize='unit_tri', warpingFormula='slaneyMel').
     */
    private fun buildSlaneyMelFilterbank(
        numFilters: Int,
        fftSize: Int,
        sampleRate: Int,
        minFreqHz: Float,
        maxFreqHz: Float,
    ): Array<FloatArray> {
        val numBins = fftSize / 2 + 1
        val minMel  = hzToMelSlaney(minFreqHz)
        val maxMel  = hzToMelSlaney(maxFreqHz)

        // numFilters + 2 points mel équirépartis → bornés/centre de chaque triangle
        val melPoints = FloatArray(numFilters + 2) { i -> minMel + i * (maxMel - minMel) / (numFilters + 1) }
        val hzPoints  = melPoints.map { melToHzSlaney(it) }
        val binPoints = hzPoints.map { hz -> (hz * fftSize / sampleRate).toInt().coerceIn(0, numBins - 1) }

        return Array(numFilters) { m ->
            val filter = FloatArray(numBins)
            val left   = binPoints[m]
            val center = binPoints[m + 1]
            val right  = binPoints[m + 2]

            if (center > left) {
                for (bin in left until center) {
                    filter[bin] = (bin - left).toFloat() / (center - left).toFloat()
                }
            }
            if (right > center) {
                for (bin in center until right) {
                    filter[bin] = (right - bin).toFloat() / (right - center).toFloat()
                }
            }

            // Normalisation "unit_tri" : aire du triangle = 1
            val width = max(1, right - left)
            val norm  = 2f / width
            for (bin in filter.indices) filter[bin] *= norm

            filter
        }
    }

    private fun applyMelFilterbankAndCompress(magnitudes: FloatArray): FloatArray {
        val mel = FloatArray(NUM_MEL_BANDS)
        for (m in 0 until NUM_MEL_BANDS) {
            var sum = 0f
            val filter = melFilterbank[m]
            val n = min(filter.size, magnitudes.size)
            for (bin in 0 until n) sum += filter[bin] * magnitudes[bin]
            // Compression logarithmique officielle Essentia : log10(1 + 10000 × mel)
            mel[m] = log10(LOG_SHIFT + LOG_SCALE * sum).toFloat()
        }
        return mel
    }
}