package com.fostiva.app.dj.analysis

import android.content.Context
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** Embeddings IA d'une piste — null si le modèle correspondant est indisponible. */
data class AiEmbeddings(
    /** Vecteur de style/genre EffNet-Discogs (dim = [DjModelConstants.EFFNET_EMBEDDING_SIZE]). */
    val effnetEmbedding: FloatArray?,
    /** Probabilités des 50 tags MSD MusiCNN (dim = [DjModelConstants.MUSICNN_TAG_COUNT]). */
    val musicnnTags: FloatArray?,
) {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}

/**
 * Fostiva — DJ IA : extracteur d'embeddings (EffNet-Discogs + MusiCNN)
 *
 * Remplace/complète le calcul mathématique maison (MFCC/chroma/rythme fait main)
 * par deux modèles spécialisés, gratuits, tournant 100% localement (TensorFlow Lite,
 * aucun réseau requis après installation) :
 *
 *   • EffNet-Discogs : "famille stylistique" — classification fine des genres/styles
 *     (issue de la taxonomie Discogs). Utilisé comme FILTRE : deux morceaux dont
 *     l'embedding EffNet est trop éloigné ne sont culturellement pas mixables.
 *
 *   • MusiCNN (msd-musicnn) : "ambiance/énergie" — 50 tags mood/genre larges
 *     (happy, chill, party, aggressive…). Utilisé pour classer les candidats
 *     SURVIVANTS du filtre EffNet selon la cohérence d'ambiance et l'évolution
 *     d'énergie souhaitée (garder ou monter légèrement, jamais casser le flow).
 *
 * Voir [com.fostiva.app.shuffle.SimilarityCalculator] pour l'utilisation de
 * ces deux vecteurs dans la décision finale du DJ (Filtrage EffNet → Classement
 * MusiCNN → Ajustement fin BPM/tonalité).
 *
 * ARCHITECTURE HYBRIDE (décidée le 2026-07-21 après tests de conversion réels) :
 *   EffNet-Discogs → TensorFlow Lite (TFLiteModelRunner), converti depuis le
 *   SavedModel officiel bs64.
 *   MusiCNN → ONNX Runtime (OnnxModelRunner), fichier .onnx officiel téléchargé
 *   directement depuis Essentia (pas de conversion — le .pb TF de ce modèle
 *   précis a un bug de conversion connu vers TFLite). Les deux runtimes
 *   cohabitent normalement, chacun garde 100% de la fidélité du modèle
 *   Essentia d'origine, aucune perte de précision.
 *
 * Si les fichiers modèles n'ont pas été ajoutés dans assets/models/ (voir
 * IA_DJ_SETUP.md), [extract] retourne un [AiEmbeddings] avec des champs null —
 * le reste du pipeline retombe alors automatiquement sur le calcul mathématique
 * (voir SmartShuffleEngine / SimilarityCalculator).
 */
@Singleton
class DjEmbeddingExtractor @Inject constructor(
    @ApplicationContext private val context: Context,
    // CORRECTIF DIAGNOSTIC (voir discussion — "crash silencieux après fin d'analyse") :
    // le crash observé se produit systématiquement PENDANT cet appel (aucune ligne de
    // log après "bpm/tonalité lus" pour le morceau concerné, et aucun "ÉCHEC" catché
    // non plus — signe d'un arrêt brutal du processus, probablement natif : TFLite/ONNX
    // JNI ou décodage MediaCodec, qui ne remonte JAMAIS comme une exception Kotlin
    // catchable). Ce logging fin permettra d'identifier au prochain crash EXACTEMENT
    // quelle étape (mel-spectrogram / EffNet / MusiCNN) et quel morceau sont en cause.
    private val djLogger: DjLogger,
) {
    private val effnetRunner by lazy {
        TFLiteModelRunner(context, DjModelConstants.EFFNET_MODEL_ASSET, DjModelConstants.EFFNET_EMBEDDING_SIZE)
    }
    private val musicnnRunner by lazy {
        OnnxModelRunner(context, DjModelConstants.MUSICNN_MODEL_ASSET, DjModelConstants.MUSICNN_TAG_COUNT)
    }

    private companion object {
        // CORRECTIF (voir discussion — pression mémoire pendant mel-spectrogram/TFLite/ONNX) :
        // même logique que AudioFeatureExtractor.EXCERPT_DURATION_MS (bpm/tonalité), valeurs
        // identiques par cohérence — un extrait de 90s au centre du morceau suffit largement
        // pour une classification genre/mood fiable.
        const val EXCERPT_DURATION_MS = 90_000L
        const val MIN_DURATION_FOR_EXCERPT_MS = 150_000L
    }

    /** true si AU MOINS un des deux modèles est disponible (fichiers présents et valides). */
    val isAnyModelAvailable: Boolean
        get() = effnetRunner.isAvailable || musicnnRunner.isAvailable

    /**
     * Extrait les embeddings IA d'un fichier audio. Calcule le mel-spectrogram
     * UNE SEULE FOIS puis le découpe en patches séparés pour chaque modèle
     * (tailles de patch différentes : 128 frames EffNet vs 187 frames MusiCNN).
     *
     * Chaque embedding de patch est moyenné (mean-pooling) sur toute la piste
     * pour obtenir une signature globale unique par chanson — cohérent avec le
     * reste du pipeline (MFCC/chroma sont déjà moyennés sur tout le fichier
     * dans AudioFeatureExtractor).
     */
    suspend fun extract(song: Song, sharedFull: DecodedAudio? = null): AiEmbeddings? = withContext(Dispatchers.Default) {
        if (!effnetRunner.isAvailable && !musicnnRunner.isAvailable) return@withContext null

        djLogger.log(
            DjLogger.Category.EXTRACTION,
            "    songId=${song.id} '${song.title}' (${song.durationMs}ms) — début mel-spectrogram",
        )
        val melStart = System.currentTimeMillis()
        // CORRECTIF (voir discussion — crash reproductible sur PLUSIEURS morceaux
        // différents et à des étapes DIFFÉRENTES à chaque fois : mel-spectrogram, EffNet,
        // ou MusiCNN selon les lancements, y compris sur des fichiers mp3 44.1kHz stéréo
        // parfaitement standards. Ce n'est PAS la signature d'un fichier "corrompu" précis
        // (qui planterait toujours au même endroit) — c'est la signature d'une PRESSION
        // MÉMOIRE qui fait tuer le processus par le système (Android/OEM), au moment où
        // ça tombe pendant l'étape la plus lourde du pipeline (mel-spectrogram sur le
        // fichier ENTIER + inférence TFLite/ONNX simultanément en mémoire). Comme pour
        // AudioFeatureExtractor (bpm/tonalité), on limite désormais l'analyse à un
        // EXTRAIT représentatif au centre du morceau plutôt que le fichier entier —
        // réduit directement la taille du buffer PCM, le nombre de frames mel, et le
        // nombre de patches envoyés à EffNet/MusiCNN, donc le pic mémoire pendant cette
        // étape. Le style/l'ambiance d'un morceau (ce que ces modèles mesurent) est une
        // propriété globalement stable, comme le bpm — un extrait suffit.
        val excerptStartUs: Long
        val excerptDurationUs: Long?
        if (song.durationMs > MIN_DURATION_FOR_EXCERPT_MS) {
            excerptStartUs = ((song.durationMs - EXCERPT_DURATION_MS) / 2).coerceAtLeast(0) * 1000L
            excerptDurationUs = EXCERPT_DURATION_MS * 1000L
            djLogger.log(
                DjLogger.Category.EXTRACTION,
                "    songId=${song.id} extrait représentatif : ${EXCERPT_DURATION_MS / 1000}s au milieu " +
                        "(départ=${excerptStartUs / 1_000_000}s, durée totale=${song.durationMs / 1000}s)",
            )
        } else {
            excerptStartUs = 0L
            excerptDurationUs = null
        }
        // DÉCODAGE UNIQUE (voir AnalysisPipeline) : si le pipeline a déjà décodé le morceau, on en tire l'extrait
        // (mêmes 90 s au milieu, même ré-échantillonnage 16 kHz) au lieu de rouvrir et re-décoder le fichier.
        val shared = sharedFull?.takeIf { AnalysisPipeline.canShare(song.durationMs) }
        val melFrames = if (shared != null) {
            val ex = AnalysisPipeline.excerpt(shared, MelSpectrogramExtractor.SAMPLE_RATE, EXCERPT_DURATION_MS, MIN_DURATION_FOR_EXCERPT_MS)
            djLogger.log(
                DjLogger.Category.EXTRACTION,
                "    songId=${song.id} extrait tiré du décodage partagé : départ=${ex.startMs / 1000}s durée=${ex.durationMs / 1000}s " +
                        "${if (ex.whole) "(morceau entier) " else ""}→ ${ex.audio.pcm16Mono.size / 2} échantillons à ${ex.audio.sampleRate} Hz",
            )
            MelSpectrogramExtractor.computeMelSpectrogram(ex.audio, "songId=${song.id}")
        } else {
            MelSpectrogramExtractor.computeMelSpectrogram(song.filePath, excerptStartUs, excerptDurationUs)
        }
        if (melFrames.isNullOrEmpty()) {
            djLogger.log(DjLogger.Category.EXTRACTION, "    songId=${song.id} mel-spectrogram vide/échoué")
            Timber.w("DjEmbeddingExtractor : mel-spectrogram vide pour '${song.title}'")
            return@withContext null
        }
        djLogger.log(
            DjLogger.Category.EXTRACTION,
            "    songId=${song.id} mel-spectrogram ok en ${System.currentTimeMillis() - melStart}ms " +
                    "(${melFrames.size} frames)",
        )

        val effnetEmbedding = if (effnetRunner.isAvailable) {
            djLogger.log(DjLogger.Category.EXTRACTION, "    songId=${song.id} début EffNet (TFLite)")
            val effnetStart = System.currentTimeMillis()
            val patches = MelSpectrogramExtractor.patchify(melFrames, DjModelConstants.EFFNET_PATCH_SIZE)
            val rawOutput = effnetRunner.runBatch(patches)
            djLogger.log(
                DjLogger.Category.EXTRACTION,
                "    songId=${song.id} EffNet (TFLite) terminé en ${System.currentTimeMillis() - effnetStart}ms " +
                        "(${patches.size} patches, sortie=${rawOutput?.size ?: 0})",
            )
            val pooled = meanPool(rawOutput ?: emptyList(), DjModelConstants.EFFNET_EMBEDDING_SIZE)
            pooled?.takeIf { isEmbeddingSane(it, "EffNet", song.title) }
        } else null

        val musicnnTags = if (musicnnRunner.isAvailable) {
            djLogger.log(DjLogger.Category.EXTRACTION, "    songId=${song.id} début MusiCNN (ONNX)")
            val musicnnStart = System.currentTimeMillis()
            val patches = MelSpectrogramExtractor.patchify(melFrames, DjModelConstants.MUSICNN_PATCH_SIZE)
            val rawOutput = musicnnRunner.runBatch(patches)
            djLogger.log(
                DjLogger.Category.EXTRACTION,
                "    songId=${song.id} MusiCNN (ONNX) terminé en ${System.currentTimeMillis() - musicnnStart}ms " +
                        "(${patches.size} patches, sortie=${rawOutput?.size ?: 0})",
            )
            val pooled = meanPool(rawOutput ?: emptyList(), DjModelConstants.MUSICNN_TAG_COUNT)
            pooled?.takeIf { isEmbeddingSane(it, "MusiCNN", song.title) }
        } else null

        if (effnetEmbedding == null && musicnnTags == null) return@withContext null

        AiEmbeddings(effnetEmbedding = effnetEmbedding, musicnnTags = musicnnTags)
    }

    /**
     * FIX v6 (2026-07-22) — DÉTECTION D'EMBEDDINGS DÉGÉNÉRÉS.
     *
     * Un pipeline mel-spectrogram/modèle mal calibré ne plante généralement
     * PAS — il produit silencieusement des vecteurs quasi constants, à zéro,
     * ou avec des NaN. Utilisés tels quels dans SimilarityCalculator, ces
     * vecteurs donnent des similarités cosinus incohérentes (parfois toutes
     * proches de 0, parfois toutes proches de 1 selon le cas) → décisions du
     * DJ qui semblent aléatoires. On rejette ici ces cas AVANT qu'ils
     * n'atteignent le calcul de similarité, et on prévient via Timber (log
     * "DjEmbeddingExtractor - embedding suspect") pour que ce soit visible
     * et diagnostiquable dans Logcat — cherche ce tag si le DJ IA semble
     * incohérent : si ce log apparaît pour BEAUCOUP de pistes, le modèle ou
     * le pipeline mel-spectrogram a probablement un vrai problème de
     * calibration à corriger (voir IA_DJ_SETUP.md, étape de validation).
     */
    private fun isEmbeddingSane(vector: FloatArray, modelName: String, songTitle: String): Boolean {
        if (vector.any { it.isNaN() || it.isInfinite() }) {
            Timber.w("DjEmbeddingExtractor : embedding $modelName invalide (NaN/Inf) pour '$songTitle' — ignoré")
            return false
        }
        val mean = vector.average().toFloat()
        var variance = 0f
        for (v in vector) variance += (v - mean) * (v - mean)
        variance /= vector.size
        if (variance < 1e-6f) {
            Timber.w(
                "DjEmbeddingExtractor : embedding $modelName quasi-constant (variance=$variance) " +
                        "pour '$songTitle' — ignoré. Si ce log revient souvent, le pipeline mel-spectrogram " +
                        "ou le modèle a probablement un problème de calibration (voir IA_DJ_SETUP.md).",
            )
            return false
        }
        return true
    }

    private fun meanPool(vectors: List<FloatArray>, size: Int): FloatArray? {
        if (vectors.isEmpty()) return null
        val sum = FloatArray(size)
        for (v in vectors) {
            for (i in 0 until min(size, v.size)) sum[i] = sum[i] + v[i]
        }
        for (i in sum.indices) sum[i] = sum[i] / vectors.size
        return sum
    }

    private fun min(a: Int, b: Int) = if (a < b) a else b
}