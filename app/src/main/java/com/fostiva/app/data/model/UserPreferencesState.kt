package com.fostiva.app.data.model

/**
 * Fostiva — Modèle domaine : État des préférences utilisateur
 *
 * Data class immuable représentant un snapshot des préférences.
 * Émise par [SettingsRepository.userPreferences] (Flow) et collectée
 * dans [SettingsViewModel].
 *
 * Distincte de [com.fostiva.app.data.prefs.UserPreferences] qui est
 * la classe DataStore (source de vérité, non exposée directement à l'UI).
 *
 * Valeurs par défaut alignées avec [UserPreferences.Defaults].
 */
data class UserPreferencesState(
    /** Fond de la page Lecture et du widget. */
    val backgroundMode: BackgroundMode = BackgroundMode.DYNAMIC_FULL,
    /** Fond d'écran personnalisé (chemin privé) ; null = aucun → fond de base. */
    val wallpaperPath: String?       = null,
    val wallpaperVeil: Float         = 0.55f,
    /** Flou du fond personnalisé : 0 = image nette (défaut) … 1 = flou maximal. */
    val wallpaperBlur: Float         = 0f,
    /** Page de confirmation Fostiva avant suppression de fichiers audio. */
    val confirmBeforeDelete: Boolean = true,
    val themeMode: ThemeMode         = ThemeMode.SYSTEM,
    /** Couleurs : false (défaut) = palette Fostiva ; true = couleurs du téléphone (Material You, Android 12+). */
    val useSystemColors: Boolean     = false,
    val autoScanOnStart: Boolean     = true,
    /** Durée minimale (secondes) sous laquelle un fichier audio est ignoré par le scan. */
    val minTrackDurationSec: Int     = 30,
    val lastScanTimestamp: Long      = 0L,
    val eqEnabled: Boolean           = false,
    val eqPresetName: String         = "Plat",
    val smartShuffleEnabled: Boolean = true,
    val lastPlayedSongId: Long       = -1L,
    val lastPlayedPositionMs: Long   = 0L,
    val aiDjAnalysisMode: AiDjAnalysisMode = AiDjAnalysisMode.BACKGROUND_ALWAYS,
    val mixMode: MixMode             = MixMode.CLASSIC,
    val fmixIntensity: FMixIntensity = FMixIntensity.NORMAL,
    /** Reprise de la lecture : mémoriser le mode d'écoute (Linéaire / Shuffle / DJ IA). */
    val rememberListenMode: Boolean  = true,
    /** Reprise de la lecture : mémoriser le dernier morceau (et sa position) pour reprendre au ▶. */
    val rememberLastSong: Boolean    = false,
    /** Page Audio › Genres : un seul genre déplié à la fois. */
    val autoCollapseGenres: Boolean  = true,
    /** Page Audio : mémoriser les tris entre deux lancements. */
    val rememberSorts: Boolean       = false,
    /** Page Audio : historique de recherche (30 dernières recherches réussies). */
    val searchHistoryEnabled: Boolean = true,
)