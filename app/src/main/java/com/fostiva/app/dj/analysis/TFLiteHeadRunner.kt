package com.fostiva.app.dj.analysis

import android.content.Context
import org.tensorflow.lite.Interpreter
import timber.log.Timber
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Fostiva — DJ IA : exécute une tête de classification pré-entraînée (Essentia model zoo)
 * sur un embedding EffNet déjà calculé.
 *
 * Différent de com.fostiva.app.ai.TFLiteModelRunner (qui traite des patches de
 * mel-spectrogram par lots de 64) : ici l'entrée est un simple vecteur [1, 1280] et
 * la sortie un vecteur [1, N] de probabilités — un seul forward pass, quasi instantané.
 *
 * Dégradation propre : si le fichier .tflite n'est pas présent dans les assets
 * (l'utilisateur ne l'a pas encore téléchargé/placé), [isAvailable] = false et
 * [run] retourne null — le reste du pipeline continue sans cette tête (voir
 * DjRankingEngine, le poids correspondant devient simplement neutre).
 */
class TFLiteHeadRunner(
    context: Context,
    assetPath: String,
    private val outputSize: Int,
) {
    private val label = assetPath.substringAfterLast('/')
    private var interpreter: Interpreter? = null

    init {
        interpreter = try {
            val buffer = loadAssetBuffer(context, assetPath)
            Interpreter(buffer)
        } catch (e: Exception) {
            Timber.i("TFLiteHeadRunner : tête '$label' absente/invalide (${e.message}) — ignorée proprement")
            null
        }
    }

    val isAvailable: Boolean get() = interpreter != null

    /** Retourne le vecteur de probabilités [outputSize], ou null si la tête est indisponible. */
    fun run(embedding: FloatArray): FloatArray? {
        val interp = interpreter ?: return null
        return try {
            val input = arrayOf(embedding)
            val output = arrayOf(FloatArray(outputSize))
            interp.run(input, output)
            output[0]
        } catch (e: Exception) {
            Timber.w("TFLiteHeadRunner : échec d'exécution pour '$label' (${e.message})")
            null
        }
    }

    /**
     * Spécifique au modèle danceability (Softmax, 2 classes complémentaires
     * ["danceable", "not_danceable"] — voir DjModelConstants). Retourne directement
     * P(danceable) = output[0]. Différent des autres têtes (Sigmoid, multi-label,
     * via [run]) — ne pas utiliser cette méthode pour genre_discogs400/moodtheme/instrument.
     */
    fun runDanceabilitySoftmax(embedding: FloatArray): Float? {
        val out = run(embedding) ?: return null
        return out.getOrNull(0)
    }

    // NOTE : plus de runBinary() ici — les modèles réellement disponibles (genre_discogs400,
    // mtg_jamendo_moodtheme, mtg_jamendo_instrument) sont tous multi-label (sortie Sigmoid,
    // N tags indépendants), pas des têtes binaires 2 classes. Voir MoodThemeTags pour
    // l'exploitation par seuil des sorties de run().

    private fun loadAssetBuffer(context: Context, assetPath: String): MappedByteBuffer {
        val afd = context.assets.openFd(assetPath)
        val stream = java.io.FileInputStream(afd.fileDescriptor)
        val channel = stream.channel
        return channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
    }

    fun close() {
        interpreter?.close()
        interpreter = null
    }
}