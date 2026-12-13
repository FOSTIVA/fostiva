package com.fostiva.app.ai

/**
 * Fostiva — DJ IA : constantes des modèles
 *
 * EffNet-Discogs : shapes CONFIRMÉES par inspection réelle du SavedModel
 * officiel (voir EFFNET_EMBEDDING_SIZE ci-dessous).
 *
 * MusiCNN : passe par ONNX (msd_musicnn.onnx, téléchargement officiel
 * direct — voir OnnxModelRunner.kt) plutôt que par conversion TFLite. Les
 * noms exacts des tenseurs d'entrée/sortie sont détectés automatiquement à
 * l'exécution (OnnxModelRunner lit sess.inputNames/outputNames) — pas besoin
 * de les connaître à l'avance, mais vérifie tout de même la shape de sortie
 * réelle (50 tags attendus) au premier lancement via les logs Timber.
 */
object AiDjConstants {

    // ── Fichiers modèles (assets/models/) ───────────────────────────
    /** EffNet-Discogs — TensorFlow Lite, converti depuis le SavedModel officiel bs64. */
    const val EFFNET_MODEL_ASSET   = "models/discogs_effnet.tflite"
    /**
     * MusiCNN — ONNX (téléchargement DIRECT, aucune conversion nécessaire) :
     * https://essentia.upf.edu/models/autotagging/msd/msd_musicnn.onnx
     * (le .pb TensorFlow pose des soucis de conversion TFLite connus sur ce
     * modèle précis — voir OnnxModelRunner.kt et IA_DJ_SETUP.md).
     */
    const val MUSICNN_MODEL_ASSET  = "models/msd_musicnn.onnx"

    // ── EffNet-Discogs (genre/style — filtrage "famille stylistique") ─
    /** Nombre de frames mel par patch d'entrée (128 = spec officielle EffNet-Discogs). */
    const val EFFNET_PATCH_SIZE = 128
    /**
     * Dimension de l'embedding en sortie (couche pénultième "embeddings",
     * PAS "activations"). CONFIRMÉ par inspection du SavedModel officiel
     * (discogs-effnet-bs64-1-savedmodel) le 2026-07-21 :
     *   entrée  "melspectrogram" : shape (64, 128, 96)
     *   sortie  "activations"    : shape (64, 400)   ← 400 styles Discogs, PAS utilisé
     *   sortie  "embeddings"     : shape (64, 1280)  ← utilisé ici
     */
    const val EFFNET_EMBEDDING_SIZE = 1280

    // ── MusiCNN (mood / tags globaux — "évolution" énergie/ambiance) ──
    /** Nombre de frames mel par patch d'entrée (187 = spec officielle MusiCNN, ~3s). */
    const val MUSICNN_PATCH_SIZE = 187
    /** 50 tags MSD (Million Song Dataset) — sortie sigmoïde du modèle msd-musicnn. */
    const val MUSICNN_TAG_COUNT = 50

    /**
     * Ordre officiel des 50 tags MSD utilisés par msd-musicnn-1
     * (source : documentation Essentia). DOIT correspondre exactement à l'ordre
     * du fichier msd-musicnn-1.json fourni avec le modèle téléchargé — si l'ordre
     * diffère, les scores "happy"/"party"/"chill" ci-dessous seront faux.
     */
    val MUSICNN_TAG_LABELS = listOf(
        "rock", "pop", "alternative", "indie", "electronic", "female vocalists",
        "dance", "00s", "alternative rock", "jazz", "beautiful", "metal",
        "chillout", "male vocalists", "classic rock", "soul", "indie rock",
        "Mellow", "electronica", "80s", "folk", "90s", "chill", "instrumental",
        "punk", "oldies", "blues", "hard rock", "ambient", "acoustic",
        "experimental", "female vocalist", "guitar", "Hip-Hop", "70s", "party",
        "country", "easy listening", "sexy", "catchy", "funk", "electro",
        "heavy metal", "Progressive rock", "60s", "rnb", "indie pop", "sad",
        "House", "happy",
    )

    /**
     * Tags utilisés pour dériver un score d'"énergie/ambiance festive" continu
     * à partir des probabilités MusiCNN (utile pour l'évolution de l'arousal
     * pendant la session DJ — voir SimilarityCalculator.aiEnergyScore).
     */
    val HIGH_ENERGY_TAGS = setOf("party", "dance", "House", "happy", "electro", "punk", "hard rock", "heavy metal")
    val LOW_ENERGY_TAGS  = setOf("chill", "chillout", "Mellow", "ambient", "acoustic", "sad", "easy listening", "instrumental")

    // ── Pipeline mel-spectrogram (voir MelSpectrogramExtractor) ───────
    const val MEL_SAMPLE_RATE = 16000
}