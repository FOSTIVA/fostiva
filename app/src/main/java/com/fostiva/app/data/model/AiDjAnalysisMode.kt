package com.fostiva.app.data.model

/**
 * Fostiva — Mode de déclenchement de l'analyse IA du DJ (EffNet + MusiCNN)
 *
 * L'analyse IA (mel-spectrogram + 2 modèles TFLite) est nettement plus
 * lourde en CPU/batterie que l'analyse mathématique existante (TarsosDSP).
 * Ce réglage (Paramètres → DJ IA) contrôle quand elle a le droit de tourner
 * en arrière-plan via [com.fostiva.app.shuffle.ShuffleAnalysisWorker].
 *
 * Dans tous les cas, l'analyse mathématique (BPM/MFCC/chroma…) continue de
 * tourner normalement — seule l'analyse IA (EffNet/MusiCNN) est concernée.
 * Si aucune piste n'a d'embeddings IA, le DJ retombe automatiquement sur
 * le calcul mathématique (voir SimilarityCalculator / SmartShuffleEngine).
 */
enum class AiDjAnalysisMode {
    /** Par défaut. Analyse IA en fond dès que des pistes non-analysées existent. */
    BACKGROUND_ALWAYS,

    /** Analyse IA uniquement quand l'appareil est en charge. */
    CHARGING_ONLY,

    /** Analyse IA désactivée — le DJ utilise uniquement le calcul mathématique. */
    DISABLED,
}