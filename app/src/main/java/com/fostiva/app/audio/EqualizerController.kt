package com.fostiva.app.audio

import com.fostiva.app.data.prefs.UserPreferences
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Audio : Contrôleur EQ orienté UI
 *
 * FIX : Ce fichier était un doublon quasi-identique d'[EqualizerManager],
 * ce qui provoquait une ambiguïté d'injection et des conflits de compilation.
 *
 * [EqualizerController] est maintenant une façade légère qui délègue
 * toutes les opérations à [EqualizerManager]. Les ViewModels (SettingsViewModel)
 * doivent injecter [EqualizerController] pour les interactions UI, tandis que
 * [FostivaMediaService] utilise directement [EqualizerManager].
 *
 * Cette séparation préserve le principe de responsabilité unique :
 * - [EqualizerManager] : gestion bas-niveau (session audio, Android EQ)
 * - [EqualizerController] : façade UI (actions utilisateur, getters pour Compose)
 */
@Singleton
class EqualizerController @Inject constructor(
    private val equalizerManager: EqualizerManager,
) {
    // ── Délégation vers EqualizerManager ─────────────────────────────

    /** Noms de tous les presets disponibles. */
    fun getPresetNames(): List<String> = equalizerManager.getPresetNames()

    /** Retourne les gains courants en dB (copie défensive). */
    fun getCurrentBands(): FloatArray = equalizerManager.getCurrentBands()

    /** True si l'EQ est activé. */
    fun isEqEnabled(): Boolean = equalizerManager.isEqEnabled()

    /** Fréquences centrales des bandes (Hz). */
    val bandFrequenciesHz: IntArray get() = EqualizerManager.BAND_FREQUENCIES_HZ

    /** Presets intégrés (nom → gains). */
    val builtInPresets: Map<String, FloatArray> get() = EqualizerManager.BUILT_IN_PRESETS

    /** Active ou désactive l'EQ. */
    suspend fun setEnabled(enabled: Boolean) =
        equalizerManager.setEnabled(enabled)

    /** Applique des gains personnalisés. */
    suspend fun applyBands(bands: FloatArray, presetName: String = "Personnalisé") =
        equalizerManager.applyBands(bands, presetName)

    /** Applique un preset par son nom. */
    suspend fun applyPreset(name: String) =
        equalizerManager.applyPreset(name)
}