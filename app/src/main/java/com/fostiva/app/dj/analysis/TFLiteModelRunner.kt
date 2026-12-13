package com.fostiva.app.dj.analysis

import android.content.Context
import org.tensorflow.lite.Interpreter
import timber.log.Timber
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Fostiva — DJ IA : wrapper TensorFlow Lite pour EffNet-Discogs
 *
 * ⚠️ CORRECTIONS suite à la conversion réelle du modèle (2026-07-21) :
 *
 *   1. SHAPE D'ENTRÉE : le SavedModel officiel EffNet-Discogs a une entrée
 *      `melspectrogram` de shape (64, 128, 96) — batch, temps, bandes mel.
 *      PAS de dimension "canal" (contrairement à ce que je supposais au
 *      départ, par analogie avec un CNN image classique). Entrée 3D, pas 4D.
 *
 *   2. BATCH FIGÉ À 64 : ce SavedModel a été exporté avec un batch STATIQUE
 *      de 64 (impossible à redimensionner à 1 — ce n'est pas une limite de
 *      TFLite, c'est la signature TensorFlow elle-même). Plutôt que de
 *      retoucher l'export du modèle (fragile, non documenté), on adapte le
 *      code : [runBatch] découpe automatiquement en groupes de [modelBatchSize]
 *      patches, complète le dernier groupe avec du padding zéro (sans incidence
 *      — un CNN en mode inférence traite chaque exemple du batch indépendamment,
 *      pas de BatchNorm calculée sur le batch courant), et ne garde que les
 *      sorties correspondant à de vrais patches.
 *
 *   3. DEUX SORTIES : le modèle a deux têtes de sortie —
 *      "activations" (64, 400) = prédiction des 400 styles Discogs
 *      "embeddings"  (64, 1280) = couche pénultième, ce qu'on veut pour la
 *      similarité cosinus entre morceaux.
 *      [outputSize] permet à [ensureLoaded] de choisir automatiquement le bon
 *      tenseur de sortie (celui dont la dernière dimension correspond).
 *
 * Gère l'absence du fichier modèle de façon silencieuse (retourne null) — permet
 * à [DjEmbeddingExtractor] de retomber proprement sur le calcul mathématique
 * seul si l'utilisateur n'a pas encore ajouté le modèle dans assets/models/.
 */
class TFLiteModelRunner(
    private val context: Context,
    private val assetPath: String,
    private val outputSize: Int,
) {
    private var interpreter: Interpreter? = null
    private var loadAttempted = false
    private var loadFailedLoggedOnce = false
    private var outputIndex = 0

    /** Batch figé dans la signature du modèle chargé (64 pour discogs-effnet-bs64). */
    var modelBatchSize: Int = 1
        private set

    /** true si le modèle a été chargé avec succès (fichier présent + valide). */
    val isAvailable: Boolean
        get() = ensureLoaded() != null

    /**
     * Exécute l'inférence sur une liste de patches mel-spectrogram [patchSize][96],
     * quelle que soit sa taille (peut être < ou > [modelBatchSize]).
     *
     * Retourne, pour chaque patch en entrée et DANS LE MÊME ORDRE, le vecteur
     * "embeddings" (pas "activations") — voir note de classe. Null si le
     * modèle est indisponible ou l'inférence échoue.
     */
    fun runBatch(patches: List<Array<FloatArray>>): List<FloatArray>? {
        if (patches.isEmpty()) return emptyList()
        val interp = ensureLoaded() ?: return null
        val batchSize = modelBatchSize
        val patchSize = patches[0].size
        val numBands  = patches[0][0].size

        val results = ArrayList<FloatArray>(patches.size)
        var offset = 0
        try {
            while (offset < patches.size) {
                val chunk = patches.subList(offset, minOf(offset + batchSize, patches.size))
                val validCount = chunk.size

                // Batch de taille EXACTE modelBatchSize — complété par des
                // patches nuls si chunk.size < batchSize. Shape [batch, patchSize, 96].
                val zeroPatch = Array(patchSize) { FloatArray(numBands) }
                val inputBatch: Array<Array<FloatArray>> = Array(batchSize) { i ->
                    if (i < validCount) chunk[i] else zeroPatch
                }
                val outputBatch = Array(batchSize) { FloatArray(outputSize) }

                interp.runForMultipleInputsOutputs(
                    arrayOf(inputBatch),
                    mapOf(outputIndex to (outputBatch as Any)),
                )

                for (i in 0 until validCount) results.add(outputBatch[i])
                offset += batchSize
            }
        } catch (e: Exception) {
            Timber.w(e, "TFLiteModelRunner : échec inférence batch sur $assetPath")
            return null
        }
        return results
    }

    private fun ensureLoaded(): Interpreter? {
        if (interpreter != null) return interpreter
        if (loadAttempted) return null
        loadAttempted = true

        interpreter = try {
            val modelBuffer = loadModelFile(assetPath)
            val interp = Interpreter(modelBuffer, Interpreter.Options().apply { setNumThreads(4) })

            // Batch figé détecté depuis la shape réelle du tenseur d'entrée
            // (ex: [64, 128, 96] → modelBatchSize = 64).
            val inputShape = interp.getInputTensor(0).shape()
            modelBatchSize = inputShape.firstOrNull()?.takeIf { it > 0 } ?: 1

            // Choix automatique de la sortie dont la dernière dimension == outputSize
            // (gère les modèles multi-sorties comme EffNet-Discogs : activations vs embeddings).
            outputIndex = (0 until interp.outputTensorCount).firstOrNull { idx ->
                interp.getOutputTensor(idx).shape().lastOrNull() == outputSize
            } ?: 0

            Timber.d(
                "TFLiteModelRunner : $assetPath chargé — batch=$modelBatchSize, " +
                        "outputIndex=$outputIndex (shape=${interp.getOutputTensor(outputIndex).shape().toList()})",
            )
            interp
        } catch (e: Exception) {
            if (!loadFailedLoggedOnce) {
                loadFailedLoggedOnce = true
                Timber.w(
                    "TFLiteModelRunner : modèle absent ou invalide ($assetPath) — " +
                            "le DJ IA retombera sur le calcul mathématique. " +
                            "Voir IA_DJ_SETUP.md pour ajouter le modèle. (${e.message})",
                )
            }
            null
        }
        return interpreter
    }

    private fun loadModelFile(assetPath: String): MappedByteBuffer {
        val afd = context.assets.openFd(assetPath)
        afd.use {
            val inputStream = it.createInputStream()
            val fileChannel = inputStream.channel
            return fileChannel.map(FileChannel.MapMode.READ_ONLY, it.startOffset, it.declaredLength)
        }
    }

    fun close() {
        interpreter?.close()
        interpreter = null
        loadAttempted = false
    }
}