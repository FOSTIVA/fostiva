package com.fostiva.app.util

/**
 * Fostiva — SOURCE UNIQUE de tout ce qui est « version ».
 *
 * ⚠ C'EST LE SEUL FICHIER À MODIFIER pour changer une version. Tout le reste en dépend :
 *  - Gradle LIT ce fichier (app/build.gradle.kts) : [NAME] devient `versionName`, [CODE] devient `versionCode`
 *    (donc BuildConfig.VERSION_NAME / VERSION_CODE, repris par le partage de musique et ses logs) ;
 *  - Préférences › À propos affiche [NAME], [AUDIO_ENGINE], [DEVELOPER] et [CONTACT_EMAIL] ;
 *    [DEVELOPER] et [CONTACT_EMAIL] viennent de [LegalIdentity] (identité légale : un seul fichier à renseigner) ;
 *  - le DJ IA, la base de features et le partage de musique lisent [DJ_ANALYSIS] / [FEATURES_ANALYSIS].
 *
 * Règle pour Gradle : garder chaque constante ci-dessous sur UNE ligne `const val X = valeur`, sans
 * commentaire en fin de ligne (Gradle les lit par motif de texte).
 *
 * ── Application ────────────────────────────────────────────────────────────────────────────────────
 *  - [NAME] : version affichée à l'utilisateur et publiée sur le site de téléchargement.
 *  - [CODE] : entier à AUGMENTER à chaque publication (jamais de baisse : Android refuse l'installation d'un code plus bas).
 *
 * ── Versions d'analyse (comparées à celles du pair avant d'importer ses analyses via le partage) ───
 *  - [DJ_ANALYSIS] (table dj_song_features, colonne analysis_version) :
 *      2 = pipeline mel « v2 » aligné sur Essentia (MelSpectrogramExtractor) ; les analyses d'avant étaient invalides.
 *      3 = grille de battements / BPM / tonalité refondus (BeatAnalysisMath, KeyDetector) ; les analyses
 *          en v2 ont un BPM quantifié et aucune tonalité : elles ne sont plus importées par le partage.
 *    ⚠ À INCRÉMENTER à chaque changement de l'algorithme d'analyse DJ (extraction, modèles, grille de
 *    battements…) : c'est la seule chose qui empêche d'importer des analyses devenues incompatibles.
 *  - [FEATURES_ANALYSIS] (table song_features — BPM / MFCC / chroma du Smart Shuffle) : à incrémenter quand
 *    cette analyse change, pour déclencher une ré-analyse et refuser les analyses incompatibles d'un pair.
 *
 * ── Informations affichées dans « À propos » ───────────────────────────────────────────────────────
 *  - [AUDIO_ENGINE] : moteur de lecture RÉEL = Media3 / ExoPlayer (FostivaMediaService.initPlayer, avec
 *    EqAudioProcessor pour l'égaliseur logiciel). À synchroniser avec `media3` dans gradle/libs.versions.toml.
 *    (VlcMediaPlayer n'est qu'un stub inutilisé : libVLC est commenté.)
 *
 * Volontairement HORS de ce fichier : les versions de FORMAT liées à la structure du code — schémas Room
 * (FostivaDatabase / DjDatabase), PROTOCOL_VERSION du partage, version du pack de playlists.
 */
object AppVersion {
    const val NAME = "1.0.0"
    const val CODE = 1

    const val DJ_ANALYSIS = 3
    const val FEATURES_ANALYSIS = 3

    const val AUDIO_ENGINE = "Media3 / ExoPlayer 1.5.1"
    const val DEVELOPER = LegalIdentity.TRADE_NAME
    const val CONTACT_EMAIL = LegalIdentity.CONTACT_EMAIL
}