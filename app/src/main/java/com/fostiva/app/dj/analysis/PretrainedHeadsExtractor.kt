package com.fostiva.app.dj.analysis

import android.content.Context
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** Résultat des têtes de classification pré-entraînées pour un morceau. */
data class PretrainedHeadsResult(
    val discogsTopStyle: String?,
    /** Top styles Discogs (JSON, nom -> score Sigmoid — plusieurs peuvent être élevés simultanément). */
    val discogsStyleJson: String?,
    /** Top tags mood/thème (JSON, nom -> score Sigmoid) — voir MoodThemeTags pour l'exploitation. */
    val moodThemeJson: String?,
    /** Top instruments détectés (JSON, nom -> score Sigmoid). */
    val instrumentJson: String?,
    /** P(danceable) — modèle Softmax dédié, trouvé séparément (voir DjModelConstants). Null si absent. */
    val danceability: Float?,
)

/**
 * Fostiva — DJ IA : fait tourner les 3 modèles DÉJÀ ENTRAÎNÉS du model zoo Essentia
 * (genre_discogs400, mtg_jamendo_moodtheme, mtg_jamendo_instrument) sur un embedding
 * EffNet déjà calculé — aucun entraînement, juste 3 forward pass supplémentaires
 * (quasi instantané).
 *
 * CORRECTION (voir discussion de conception) : les 3 modèles sont des classifieurs
 * SIGMOID multi-label (pas Softmax) — plusieurs tags peuvent avoir un score élevé
 * simultanément, la somme des scores n'est PAS censée valoir 1. Il n'existe pas de
 * têtes binaires séparées par humeur, ni de modèle danceability dédié dans le zoo
 * officiel — cette information reste donc indisponible (géré en valeur neutre par
 * MoodThemeTags/MetadataFallback en aval, jamais de plantage).
 *
 * L'utilisateur place lui-même les fichiers .tflite + *_labels.json convertis dans
 * app/src/main/assets/dj/ (voir DjModelConstants pour les noms exacts attendus).
 * Toute tête absente est simplement ignorée.
 */
@Singleton
class PretrainedHeadsExtractor @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val gson = Gson()

    private val genreRunner by lazy {
        TFLiteHeadRunner(context, DjModelConstants.GENRE_DISCOGS400_ASSET, DjModelConstants.GENRE_DISCOGS400_CLASS_COUNT)
    }
    private val moodThemeRunner by lazy {
        TFLiteHeadRunner(context, DjModelConstants.MOOD_THEME_ASSET, DjModelConstants.MOOD_THEME_CLASS_COUNT)
    }
    private val instrumentRunner by lazy {
        TFLiteHeadRunner(context, DjModelConstants.INSTRUMENT_ASSET, DjModelConstants.INSTRUMENT_CLASS_COUNT)
    }
    private val danceabilityRunner by lazy {
        TFLiteHeadRunner(context, DjModelConstants.DANCEABILITY_ASSET, DjModelConstants.DANCEABILITY_CLASS_COUNT)
    }

    private val discogsLabels: List<String>? by lazy { loadLabels(DjModelConstants.GENRE_DISCOGS400_LABELS_ASSET) }
    private val moodThemeLabels: List<String>? by lazy { loadLabels(DjModelConstants.MOOD_THEME_LABELS_ASSET) }
    private val instrumentLabels: List<String>? by lazy { loadLabels(DjModelConstants.INSTRUMENT_LABELS_ASSET) }

    val anyHeadAvailable: Boolean
        get() = genreRunner.isAvailable || moodThemeRunner.isAvailable || instrumentRunner.isAvailable

    fun extract(effnetEmbedding: FloatArray): PretrainedHeadsResult {
        val (topStyle, styleJson) = runMultiLabel(
            genreRunner, discogsLabels, 20, effnetEmbedding,
        )
        val (_, moodJson) = runMultiLabel(
            moodThemeRunner, moodThemeLabels, DjModelConstants.MOOD_THEME_TOP_N, effnetEmbedding,
        )
        val (_, instrumentJson) = runMultiLabel(
            instrumentRunner, instrumentLabels, DjModelConstants.INSTRUMENT_TOP_N, effnetEmbedding,
        )

        return PretrainedHeadsResult(
            discogsTopStyle = topStyle,
            discogsStyleJson = styleJson,
            moodThemeJson = moodJson,
            instrumentJson = instrumentJson,
            danceability = danceabilityRunner.runDanceabilitySoftmax(effnetEmbedding),
        )
    }

    /**
     * Fait tourner une tête multi-label, retourne (label le plus élevé, JSON des top-N
     * au-dessus du seuil). Sortie Sigmoid : les scores sont indépendants, PAS de
     * normalisation en somme=1 (voir note de classe).
     */
    private fun runMultiLabel(
        runner: TFLiteHeadRunner, labels: List<String>?, topN: Int, embedding: FloatArray,
        threshold: Float = DjModelConstants.MULTI_LABEL_THRESHOLD,
    ): Pair<String?, String?> {
        if (!runner.isAvailable) return null to null
        val probs = runner.run(embedding) ?: return null to null

        val named = probs.withIndex().associate { (idx, p) -> (labels?.getOrNull(idx) ?: "class_$idx") to p }
        val top = named.entries.sortedByDescending { it.value }
        val topLabel = top.firstOrNull()?.key
        val topMap = top.filter { it.value >= threshold }.take(topN).associate { it.key to it.value }
            .ifEmpty { top.take(3).associate { it.key to it.value } } // filet de sécurité si rien ne dépasse le seuil
        return topLabel to gson.toJson(topMap)
    }

    private fun loadLabels(assetPath: String): List<String>? = try {
        context.assets.open(assetPath).use { input ->
            val json = input.bufferedReader().readText()
            gson.fromJson(json, Array<String>::class.java).toList()
        }
    } catch (e: Exception) {
        Timber.i("PretrainedHeadsExtractor : labels absents pour '$assetPath' (${e.message}) — affichage par index")
        null
    }
}