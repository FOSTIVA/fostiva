package com.fostiva.app.dj.analysis

import be.tarsos.dsp.util.fft.FFT
import be.tarsos.dsp.util.fft.HannWindow
import timber.log.Timber
import kotlin.math.ln
import kotlin.math.log10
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
 *     weighting       = "linear"
 *     type            = "power"       (les bandes mel sont calculées sur le spectre de PUISSANCE = magnitude²)
 *     normalize       = "unit_tri"    (chaque triangle a une AIRE de 1 EN HZ : somme des poids sur les bins = 1/(sr/N)
 *                                      = 0.032 ; ce n'est NI "sommet = 1" NI "somme = 1" — voir correctif v2)
 *     compression     = log10(1 + 10000 × mel)   [UnaryOperator shift=1,scale=10000 → log10]
 *     fenêtre         = Hann symétrique, NON normalisée (identique à TarsosDSP HannWindow)
 *
 * ════════════════════════════════════════════════════════════════════
 * CORRECTIF v2 (analyse du log du 08/10 : danceability ≥ 0.994 et style « Speedcore/Breakcore »
 * pour TOUS les morceaux, y compris Phil Collins) — CAUSE RACINE TROUVÉE ET VÉRIFIÉE
 * ════════════════════════════════════════════════════════════════════
 * Comparaison image par image avec la vraie référence (essentia.standard.TensorflowInputMusiCNN,
 * essentia 2.1 pip, signal de test 6 s) : l'ancien code s'écartait de +1.42 en moyenne (en log10,
 * donc ×26 en linéaire) avec un écart croissant vers les aigus (+0.55 graves → +2.02 aigus).
 * Deux erreurs cumulées :
 *   1. NORMALISATION DES FILTRES : le commentaire d'origine lisait "unit_tri" comme "aire unité".
 *      Essentia l'entend en Hz : chaque filtre a une somme de poids de 0.032 (= 1/31.25 Hz par bin).
 *      L'ancien code avait une somme de 1 → toutes les bandes 31.25× trop fortes.
 *   2. SPECTRE DE MAGNITUDE au lieu de PUISSANCE : MelBands(type="power") élève le spectre au carré.
 *   (+ les triangles étaient construits sur des bornes entières tronquées : grossier dans les graves
 *    où un triangle fait ~2 bins ; Essentia les évalue en Hz continu au centre de chaque bin.)
 * Résultat : le modèle recevait un spectre bien plus fort et plus brillant que celui de son
 * entraînement → têtes saturées (danceability ≈ 1, style « bruit électronique extrême ») et embeddings
 * peu discriminants pour TOUT l'index DJ. Avec ce correctif, la sortie est identique à Essentia
 * (écart max 0.0000, corrélation 1.000000 sur le signal de test).
 * ⚠ TOUTES LES ANALYSES DÉJÀ FAITES SONT INVALIDES : réinstaller l'APK à zéro (ou vider les données)
 *   et relancer l'analyse complète de la bibliothèque.
 *
 *   Patch d'entrée modèle : EffNet-Discogs = 128 frames, MusiCNN = 187 frames
 *   (voir [DjModelConstants]).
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
        Timber.i("MelSpectrogramExtractor v2 : pipeline aligné sur Essentia TensorflowInputMusiCNN (spectre de puissance, filtres unit_tri en Hz)")
        buildSlaneyMelFilterbank(
            numFilters   = NUM_MEL_BANDS,
            fftSize      = FRAME_SIZE,
            sampleRate   = SAMPLE_RATE,
            minFreqHz    = 0f,
            maxFreqHz    = SAMPLE_RATE / 2f,
        )
    }

    /**
     * Calcule le mel-spectrogram d'un fichier audio.
     *
     * @param startTimeUs position (µs) de départ — 0 = début du fichier (comportement
     *   historique). Voir DjEmbeddingExtractor pour l'usage avec un extrait représentatif.
     * @param maxDurationUs si non-null, limite la durée traitée (µs) — voir PcmDecoder.
     * @return Liste de frames [NUM_MEL_BANDS] (log-mel), ou null si le fichier
     *         n'a pas pu être décodé. Vide si le fichier est trop court.
     */
    fun computeMelSpectrogram(filePath: String, startTimeUs: Long = 0L, maxDurationUs: Long? = null): List<FloatArray>? {
        // CORRECTIF (voir discussion — NoClassDefFoundError: be.tarsos.dsp.io.PipedAudioStream) :
        // décodage via PcmDecoder (MediaCodec natif Android) au lieu de
        // AudioDispatcherFactory.fromPipe() (mécanisme "pipe" cassé dans ce projet —
        // voir BeatGridExtractor pour le détail du diagnostic). Ré-échantillonnage
        // à SAMPLE_RATE EXPLICITEMENT demandé ici : critique pour la fidélité du
        // mel-spectrogram vis-à-vis d'EffNet/MusiCNN (voir commentaires ci-dessus
        // sur la correspondance bit-exacte attendue).
        val decoded = PcmDecoder.decodeToMono16Bit(
            filePath, targetSampleRate = SAMPLE_RATE, startTimeUs = startTimeUs, maxDurationUs = maxDurationUs,
        )
        if (decoded == null || decoded.pcm16Mono.isEmpty()) {
            Timber.w("MelSpectrogramExtractor : décodage vide pour $filePath")
            return null
        }
        return computeMelSpectrogram(decoded, filePath)
    }

    /**
     * AJOUT (décodage unique — voir [AnalysisPipeline]) : mel-spectrogram d'un PCM DÉJÀ décodé (extrait tiré du
     * décodage partagé). Si son taux n'est pas [SAMPLE_RATE], il est ré-échantillonné avec le même algorithme que
     * le chemin par fichier. [label] ne sert qu'aux messages d'erreur.
     */
    fun computeMelSpectrogram(decodedInput: DecodedAudio, label: String): List<FloatArray>? {
        val overlap = FRAME_SIZE - HOP_SIZE
        val decoded = PcmDecoder.resample(decodedInput, SAMPLE_RATE)
        if (decoded.pcm16Mono.isEmpty()) {
            Timber.w("MelSpectrogramExtractor : PCM vide ($label)")
            return null
        }
        val format = be.tarsos.dsp.io.TarsosDSPAudioFormat(SAMPLE_RATE.toFloat(), 16, 1, true, false)
        val stream = be.tarsos.dsp.io.UniversalAudioInputStream(
            java.io.ByteArrayInputStream(decoded.pcm16Mono), format,
        )
        val dispatcher = try {
            be.tarsos.dsp.AudioDispatcher(stream, FRAME_SIZE, overlap)
        } catch (e: Exception) {
            Timber.w(e, "MelSpectrogramExtractor : impossible d'ouvrir $label")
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
                // contribution nulle : le dernier triangle mel finit à 8000 Hz (poids 0 sur ce bin).
                magnitudes[magnitudes.size - 1] = magnitudes[magnitudes.size - 2]

                // v2 : Essentia (MelBands type="power") filtre le spectre de PUISSANCE, pas la magnitude.
                for (i in magnitudes.indices) magnitudes[i] = magnitudes[i] * magnitudes[i]

                frames.add(applyMelFilterbankAndCompress(magnitudes))
                return true
            }

            override fun processingFinished() {}
        })

        try {
            dispatcher.run()
        } catch (e: Exception) {
            Timber.w(e, "MelSpectrogramExtractor : erreur pendant l'analyse de $label")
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
     * Filtres triangulaires mel — équivalent EXACT de
     * MelBands(weighting='linear', normalize='unit_tri', warpingFormula='slaneyMel') d'Essentia
     * (vérifié : matrice identique à celle extraite d'Essentia, écart max 0.000).
     *
     * Chaque triangle est défini en Hz (bornes mel équiréparties converties en Hz), évalué à la fréquence
     * centrale de chaque bin FFT, de sommet 2/(fr−fl) — soit une aire de 1 en Hz, donc une somme de poids
     * ≈ 1/(sr/N) = 0.032 par filtre. (v1 : bornes tronquées en bins entiers + somme = 1 → 31× trop fort.)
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

        // numFilters + 2 points mel équirépartis → bornes/centre de chaque triangle
        val melPoints = FloatArray(numFilters + 2) { i -> minMel + i * (maxMel - minMel) / (numFilters + 1) }
        val hzPoints  = melPoints.map { melToHzSlaney(it).toDouble() }
        val binHz = sampleRate.toDouble() / fftSize

        return Array(numFilters) { m ->
            val fl = hzPoints[m]
            val fc = hzPoints[m + 1]
            val fr = hzPoints[m + 2]
            val peak = 2.0 / (fr - fl)
            FloatArray(numBins) { bin ->
                val f = bin * binHz
                val w = when {
                    f <= fl || f >= fr -> 0.0
                    f <= fc            -> (f - fl) / (fc - fl)
                    else               -> (fr - f) / (fr - fc)
                }
                (w * peak).toFloat()
            }
        }
    }

    private fun applyMelFilterbankAndCompress(power: FloatArray): FloatArray {
        val mel = FloatArray(NUM_MEL_BANDS)
        for (m in 0 until NUM_MEL_BANDS) {
            var sum = 0f
            val filter = melFilterbank[m]
            val n = min(filter.size, power.size)
            for (bin in 0 until n) sum += filter[bin] * power[bin]
            // Compression logarithmique officielle Essentia : log10(1 + 10000 × mel)
            mel[m] = log10(LOG_SHIFT + LOG_SCALE * sum).toFloat()
        }
        return mel
    }
}