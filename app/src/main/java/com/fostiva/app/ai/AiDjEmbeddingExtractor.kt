package com.fostiva.app.ai

import android.content.Context
import com.fostiva.app.data.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** Embeddings IA d'une piste — null si le modèle correspondant est indisponible. */
data class AiEmbeddings(
    /** Vecteur de style/genre EffNet-Discogs (dim = [AiDjConstants.EFFNET_EMBEDDING_SIZE]). */
    val effnetEmbedding: FloatArray?,
    /** Probabilités des 50 tags MSD MusiCNN (dim = [AiDjConstants.MUSICNN_TAG_COUNT]). */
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
class AiDjEmbeddingExtractor @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val effnetRunner by lazy {
        TFLiteModelRunner(context, AiDjConstants.EFFNET_MODEL_ASSET, AiDjConstants.EFFNET_EMBEDDING_SIZE)
    }
    private val musicnnRunner by lazy {
        OnnxModelRunner(context, AiDjConstants.MUSICNN_MODEL_ASSET, AiDjConstants.MUSICNN_TAG_COUNT)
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
    suspend fun extract(song: Song): AiEmbeddings? = withContext(Dispatchers.Default) {
        if (!effnetRunner.isAvailable && !musicnnRunner.isAvailable) return@withContext null

        val melFrames = MelSpectrogramExtractor.computeMelSpectrogram(song.filePath)
        if (melFrames.isNullOrEmpty()) {
            Timber.w("AiDjEmbeddingExtractor : mel-spectrogram vide pour '${song.title}'")
            return@withContext null
        }

        val effnetEmbedding = if (effnetRunner.isAvailable) {
            val patches = MelSpectrogramExtractor.patchify(melFrames, AiDjConstants.EFFNET_PATCH_SIZE)
            val pooled = meanPool(effnetRunner.runBatch(patches) ?: emptyList(), AiDjConstants.EFFNET_EMBEDDING_SIZE)
            pooled?.takeIf { isEmbeddingSane(it, "EffNet", song.title) }
        } else null

        val musicnnTags = if (musicnnRunner.isAvailable) {
            val patches = MelSpectrogramExtractor.patchify(melFrames, AiDjConstants.MUSICNN_PATCH_SIZE)
            val pooled = meanPool(musicnnRunner.runBatch(patches) ?: emptyList(), AiDjConstants.MUSICNN_TAG_COUNT)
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
     * "AiDjEmbeddingExtractor - embedding suspect") pour que ce soit visible
     * et diagnostiquable dans Logcat — cherche ce tag si le DJ IA semble
     * incohérent : si ce log apparaît pour BEAUCOUP de pistes, le modèle ou
     * le pipeline mel-spectrogram a probablement un vrai problème de
     * calibration à corriger (voir IA_DJ_SETUP.md, étape de validation).
     */
    private fun isEmbeddingSane(vector: FloatArray, modelName: String, songTitle: String): Boolean {
        if (vector.any { it.isNaN() || it.isInfinite() }) {
            Timber.w("AiDjEmbeddingExtractor : embedding $modelName invalide (NaN/Inf) pour '$songTitle' — ignoré")
            return false
        }
        val mean = vector.average().toFloat()
        var variance = 0f
        for (v in vector) variance += (v - mean) * (v - mean)
        variance /= vector.size
        if (variance < 1e-6f) {
            Timber.w(
                "AiDjEmbeddingExtractor : embedding $modelName quasi-constant (variance=$variance) " +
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