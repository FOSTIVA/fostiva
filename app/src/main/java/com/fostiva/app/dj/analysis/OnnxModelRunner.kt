package com.fostiva.app.dj.analysis

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import timber.log.Timber
import java.nio.FloatBuffer

/**
 * Fostiva — DJ IA : wrapper ONNX Runtime pour MusiCNN (msd_musicnn.onnx)
 *
 * POURQUOI ONNX ET PAS TFLITE ICI :
 *   Le .pb TensorFlow de MusiCNN pose des problèmes de conversion TFLite
 *   spécifiques (bug connu de onnx2tf sur des opérations Concat/Transpose de
 *   ce graphe). En revanche, Essentia distribue un export ONNX OFFICIEL,
 *   prêt à l'emploi, en téléchargement direct :
 *     https://essentia.upf.edu/models/autotagging/msd/msd_musicnn.onnx
 *   Aucune conversion n'est nécessaire pour ce modèle — seulement pour
 *   EffNet-Discogs (voir TFLiteModelRunner + IA_DJ_SETUP.md).
 *
 *   EffNet reste en TFLite (déjà validé et fonctionnel), MusiCNN passe par
 *   ONNX Runtime — les deux runners cohabitent normalement dans
 *   [DjEmbeddingExtractor], c'est une architecture tout à fait courante
 *   pour ce genre de pipeline.
 *
 * Le batch du modèle ONNX MusiCNN peut lui aussi être figé (à vérifier après
 * téléchargement — voir IA_DJ_SETUP.md, étape de validation). Ce runner
 * applique la même stratégie de découpage/padding par lot que
 * [TFLiteModelRunner] pour rester robuste dans tous les cas.
 */
class OnnxModelRunner(
    private val context: Context,
    private val assetPath: String,
    private val outputSize: Int,
) {
    private var session: OrtSession? = null
    private var env: OrtEnvironment? = null
    private var loadAttempted = false
    private var loadFailedLoggedOnce = false
    private var inputName: String = ""
    private var outputName: String = ""

    /** Batch figé détecté dans la signature d'entrée du modèle (1 si dynamique/non détecté). */
    var modelBatchSize: Int = 1
        private set

    val isAvailable: Boolean
        get() = ensureLoaded() != null

    /**
     * Exécute l'inférence sur une liste de patches mel-spectrogram [patchSize][96].
     * Découpe automatiquement en groupes de [modelBatchSize] (avec padding zéro
     * pour le dernier groupe), ne garde que les sorties réelles, dans l'ordre.
     */
    fun runBatch(patches: List<Array<FloatArray>>): List<FloatArray>? {
        if (patches.isEmpty()) return emptyList()
        val sess = ensureLoaded() ?: return null
        val ortEnv = env ?: return null

        val batchSize = modelBatchSize
        val patchSize = patches[0].size
        val numBands  = patches[0][0].size

        val results = ArrayList<FloatArray>(patches.size)
        var offset = 0
        try {
            while (offset < patches.size) {
                val chunk = patches.subList(offset, minOf(offset + batchSize, patches.size))
                val validCount = chunk.size

                // Buffer plat [batch * patchSize * numBands], rempli en row-major,
                // complété par des zéros pour les emplacements de padding.
                val flat = FloatArray(batchSize * patchSize * numBands)
                for (b in 0 until validCount) {
                    val patch = chunk[b]
                    for (t in 0 until patchSize) {
                        System.arraycopy(patch[t], 0, flat, (b * patchSize + t) * numBands, numBands)
                    }
                }

                val inputTensor = OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(flat),
                    longArrayOf(batchSize.toLong(), patchSize.toLong(), numBands.toLong()),
                )

                inputTensor.use {
                    sess.run(mapOf(inputName to it)).use { outputs ->
                        @Suppress("UNCHECKED_CAST")
                        val outputArray = outputs[outputName]
                            .orElseThrow { IllegalStateException("Sortie '$outputName' absente") }
                            .value as Array<FloatArray>
                        for (i in 0 until validCount) results.add(outputArray[i])
                    }
                }
                offset += batchSize
            }
        } catch (e: Exception) {
            Timber.w(e, "OnnxModelRunner : échec inférence batch sur $assetPath")
            return null
        }
        return results
    }

    private fun ensureLoaded(): OrtSession? {
        if (session != null) return session
        if (loadAttempted) return null
        loadAttempted = true

        session = try {
            val ortEnv = OrtEnvironment.getEnvironment()
            env = ortEnv
            val modelBytes = context.assets.open(assetPath).use { it.readBytes() }
            val sess = ortEnv.createSession(modelBytes, OrtSession.SessionOptions())

            inputName  = sess.inputNames.first()
            outputName = sess.outputNames.firstOrNull { name ->
                sess.outputInfo[name]?.info.toString().contains(outputSize.toString())
            } ?: sess.outputNames.first()

            val inputShape = (sess.inputInfo[inputName]?.info as? ai.onnxruntime.TensorInfo)?.shape
            modelBatchSize = inputShape?.firstOrNull()?.takeIf { it > 0 }?.toInt() ?: 1

            Timber.d(
                "OnnxModelRunner : $assetPath chargé — input='$inputName', output='$outputName', " +
                        "batch=$modelBatchSize (shape=${inputShape?.toList()})",
            )
            sess
        } catch (e: Exception) {
            if (!loadFailedLoggedOnce) {
                loadFailedLoggedOnce = true
                Timber.w(
                    "OnnxModelRunner : modèle absent ou invalide ($assetPath) — " +
                            "le DJ IA retombera sur le calcul mathématique. " +
                            "Voir IA_DJ_SETUP.md pour ajouter le modèle. (${e.message})",
                )
            }
            null
        }
        return session
    }

    fun close() {
        session?.close()
        session = null
        loadAttempted = false
    }
}