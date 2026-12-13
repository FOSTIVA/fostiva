package com.fostiva.app.data.repository

import com.fostiva.app.data.dao.SongDao
import com.fostiva.app.data.model.AiDjAnalysisMode
import com.fostiva.app.data.model.BackgroundMode
import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.data.model.MixMode
import com.fostiva.app.data.model.ThemeMode
import com.fostiva.app.data.model.UserPreferencesState
import com.fostiva.app.data.prefs.UserPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Repository : Préférences utilisateur
 *
 * Délègue à [UserPreferences] (DataStore) — unique source de vérité.
 * Exposé à [SettingsViewModel] via injection Hilt.
 *
 * FIX CYCLE HILT :
 *   LibraryScanner a été retiré du constructeur. Il créait un cycle circulaire :
 *   LibraryScanner → SettingsRepository → LibraryScanner.
 *   Le scan forcé est maintenant déclenché directement depuis [SettingsViewModel]
 *   qui injecte LibraryScanner séparément.
 *
 * REFONTE PRÉFÉRENCES : plus de « dossiers inclus » (le scan explore tout) — seuls les dossiers
 * exclus sont gérés ; ajout du thème et de la durée minimale des morceaux.
 */
@Singleton
class SettingsRepository @Inject constructor(
    private val prefs: UserPreferences,
    private val songDao: SongDao,
) {
    // ── Flow principal ────────────────────────────────────────────────

    private val coreState: Flow<UserPreferencesState> = combine(
        prefs.autoScan,
        prefs.eqEnabled,
        prefs.eqPresetName,
        prefs.smartShuffleEnabled,
    ) { autoScan, eqEnabled, eqPreset, smartShuffle ->
        UserPreferencesState(
            autoScanOnStart     = autoScan,
            eqEnabled           = eqEnabled,
            eqPresetName        = eqPreset,
            smartShuffleEnabled = smartShuffle,
        )
    }

    private val extraState: Flow<UserPreferencesState> = combine(
        prefs.aiDjAnalysisMode,
        prefs.mixMode,
        prefs.fmixIntensity,
        prefs.themeMode,
        prefs.minTrackDurationSec,
    ) { aiMode, mix, intensity, theme, minDuration ->
        UserPreferencesState(
            aiDjAnalysisMode    = aiMode,
            mixMode             = mix,
            fmixIntensity       = intensity,
            themeMode           = theme,
            minTrackDurationSec = minDuration,
        )
    }

    /** Fonds (mode de la page Lecture / widget, fond personnalisé, voile) et confirmation de suppression. */
    private val appearanceState: Flow<UserPreferencesState> = combine(
        prefs.backgroundMode,
        prefs.wallpaperPath,
        prefs.wallpaperVeil,
        prefs.wallpaperBlur,
        prefs.confirmBeforeDelete,
    ) { bgMode, wallpaper, veil, blur, confirmDelete ->
        UserPreferencesState(
            backgroundMode      = bgMode,
            wallpaperPath       = wallpaper,
            wallpaperVeil       = veil,
            wallpaperBlur       = blur,
            confirmBeforeDelete = confirmDelete,
        )
    }

    /** Reprise de la lecture + page Audio (réglages ajoutés lors de l'audit de la mémorisation). */
    private val memoryState: Flow<UserPreferencesState> = combine(
        prefs.rememberListenMode,
        prefs.rememberLastSong,
        prefs.autoCollapseGenres,
        prefs.rememberSorts,
        prefs.searchHistoryEnabled,
    ) { rememberMode, rememberSong, collapseGenres, rememberSorts, searchHistory ->
        UserPreferencesState(
            rememberListenMode = rememberMode,
            rememberLastSong   = rememberSong,
            autoCollapseGenres = collapseGenres,
            rememberSorts      = rememberSorts,
            searchHistoryEnabled = searchHistory,
        )
    }

    val userPreferences: Flow<UserPreferencesState> = combine(
        coreState,
        extraState,
        appearanceState,
        memoryState,
        prefs.lastScanTimestamp,
    ) { core, extra, appearance, memory, lastScan ->
        core.copy(
            rememberListenMode  = memory.rememberListenMode,
            rememberLastSong    = memory.rememberLastSong,
            autoCollapseGenres  = memory.autoCollapseGenres,
            rememberSorts       = memory.rememberSorts,
            searchHistoryEnabled = memory.searchHistoryEnabled,
            backgroundMode      = appearance.backgroundMode,
            wallpaperPath       = appearance.wallpaperPath,
            wallpaperVeil       = appearance.wallpaperVeil,
            wallpaperBlur       = appearance.wallpaperBlur,
            confirmBeforeDelete = appearance.confirmBeforeDelete,
            aiDjAnalysisMode    = extra.aiDjAnalysisMode,
            mixMode             = extra.mixMode,
            fmixIntensity       = extra.fmixIntensity,
            themeMode           = extra.themeMode,
            minTrackDurationSec = extra.minTrackDurationSec,
            lastScanTimestamp   = lastScan,
        )
    }.combine(prefs.useSystemColors) { state, systemColors ->
        state.copy(useSystemColors = systemColors)
    }

    /** Thème seul — léger, utilisé par FostivaApp / SplashActivity pour appliquer le thème dès l'ouverture. */
    val themeMode: Flow<ThemeMode> = prefs.themeMode

    /** Couleurs du téléphone (Material You) au lieu de la palette Fostiva — léger, lu par FostivaApp / SplashActivity. */
    val useSystemColors: Flow<Boolean> = prefs.useSystemColors

    /** Fond d'écran personnalisé + voile — légers, utilisés par FostivaApp pour poser le fond sous les pages. */
    val wallpaperPath: Flow<String?> = prefs.wallpaperPath
    val wallpaperVeil: Flow<Float> = prefs.wallpaperVeil
    val wallpaperBlur: Flow<Float> = prefs.wallpaperBlur

    /** Faisceaux (spotlights) de la scène animée de la page Lecture — désactivés par défaut. */
    val showSpotlights: Flow<Boolean> = prefs.showSpotlights

    suspend fun setShowSpotlights(enabled: Boolean) = prefs.setShowSpotlights(enabled)

    // ── Setters ───────────────────────────────────────────────────────

    suspend fun setBackgroundMode(mode: BackgroundMode) =
        prefs.setBackgroundMode(mode)

    suspend fun setWallpaperPath(path: String?) =
        prefs.setWallpaperPath(path)

    suspend fun setWallpaperVeil(veil: Float) =
        prefs.setWallpaperVeil(veil)

    suspend fun setWallpaperBlur(blur: Float) =
        prefs.setWallpaperBlur(blur)

    suspend fun setConfirmBeforeDelete(enabled: Boolean) =
        prefs.setConfirmBeforeDelete(enabled)

    suspend fun setThemeMode(mode: ThemeMode) =
        prefs.setThemeMode(mode)

    suspend fun setUseSystemColors(enabled: Boolean) =
        prefs.setUseSystemColors(enabled)

    suspend fun setAutoScanOnStartup(enabled: Boolean) =
        prefs.setAutoScan(enabled)

    suspend fun setMinTrackDurationSec(sec: Int) =
        prefs.setMinTrackDurationSec(sec)

    suspend fun setEqEnabled(enabled: Boolean) =
        prefs.setEqEnabled(enabled)

    suspend fun setEqPreset(presetName: String) =
        prefs.setEqPreset(presetName, buildCurrentBandsJson())

    suspend fun setSmartShuffleEnabled(enabled: Boolean) =
        prefs.setSmartShuffleEnabled(enabled)

    suspend fun setAiDjAnalysisMode(mode: AiDjAnalysisMode) =
        prefs.setAiDjAnalysisMode(mode)

    suspend fun setMixMode(mode: MixMode) =
        prefs.setMixMode(mode)

    suspend fun setFmixIntensity(intensity: FMixIntensity) =
        prefs.setFmixIntensity(intensity)

    // ── Reprise de la lecture et page Audio ───────────────────────────

    suspend fun setRememberListenMode(enabled: Boolean) =
        prefs.setRememberListenMode(enabled)

    suspend fun setRememberLastSong(enabled: Boolean) =
        prefs.setRememberLastSong(enabled)

    suspend fun setAutoCollapseGenres(enabled: Boolean) =
        prefs.setAutoCollapseGenres(enabled)

    suspend fun setRememberSorts(enabled: Boolean) =
        prefs.setRememberSorts(enabled)

    /** Désactiver l'historique de recherche l'efface aussitôt (voir UserPreferences). */
    suspend fun setSearchHistoryEnabled(enabled: Boolean) =
        prefs.setSearchHistoryEnabled(enabled)

    suspend fun clearSearchHistory() =
        prefs.clearSearchHistory()

    // ── Dossiers exclus ───────────────────────────────────────────────

    fun getExcludedFolders(): Flow<String> = prefs.excludedFoldersJson

    suspend fun setExcludedFolders(foldersJson: String) = prefs.setExcludedFolders(foldersJson)

    suspend fun getExcludedFoldersList(): List<String> {
        val json = prefs.excludedFoldersJson.first()
        return if (json.isBlank()) emptyList() else json.split("|").filter { it.isNotBlank() }
    }

    // ── Stats bibliothèque ────────────────────────────────────────────

    suspend fun getScanStats(): ScanStatsSnapshot = withContext(Dispatchers.IO) {
        ScanStatsSnapshot(
            total    = songDao.getTotalSongCount(),
            analyzed = songDao.getAnalyzedSongCount(),
            missing  = songDao.getMissingSongCount(),
        )
    }

    // ── Helper privé ──────────────────────────────────────────────────

    private fun buildCurrentBandsJson(): String = "0.0,0.0,0.0,0.0,0.0"
}

data class ScanStatsSnapshot(
    val total: Int = 0,
    val analyzed: Int = 0,
    val missing: Int = 0,
)