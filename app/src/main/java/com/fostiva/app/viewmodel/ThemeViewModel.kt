package com.fostiva.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.data.model.ThemeMode
import com.fostiva.app.data.repository.SettingsRepository
import com.fostiva.app.ui.settings.SettingsLog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Fostiva — ViewModel minimal du thème (Système / Clair / Sombre).
 *
 * Lu par FostivaApp dès l'ouverture pour appliquer le thème choisi dans Préférences › Apparence à TOUTE
 * l'application. Volontairement séparé de [SettingsViewModel] (plus lourd : égaliseur, scan, autorisations)
 * pour ne rien charger de superflu au démarrage. Démarrage immédiat (Eagerly) : la valeur enregistrée
 * est lue sans attendre l'ouverture des Préférences.
 */
@HiltViewModel
class ThemeViewModel @Inject constructor(
    settingsRepository: SettingsRepository,
    private val settingsLog: SettingsLog,
) : ViewModel() {

    val themeMode: StateFlow<ThemeMode> = settingsRepository.themeMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.SYSTEM)

    /** Couleurs du téléphone (Material You) au lieu de la palette Fostiva — désactivé par défaut. */
    val useSystemColors: StateFlow<Boolean> = settingsRepository.useSystemColors
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        // Journal : couleurs réellement appliquées à l'ouverture, puis à chaque changement (thème ou source des couleurs).
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(themeMode, useSystemColors) { mode, system -> mode to system }
                .collect { (mode, system) ->
                    settingsLog.i("Couleurs", "Application › thème=${mode.name} (${mode.label}), source des couleurs=" +
                            (if (system) "système (Material You, si Android 12+)" else "palette Fostiva (rouge de marque + accents harmonisés)"))
                }
        }
    }

    /** Fond d'écran personnalisé (null = aucun → fond de base) — posé par FostivaApp sous Audio / Playlists / Préférences. */
    val wallpaperPath: StateFlow<String?> = settingsRepository.wallpaperPath
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Intensité du voile de lisibilité posé sur le fond personnalisé. */
    val wallpaperVeil: StateFlow<Float> = settingsRepository.wallpaperVeil
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0.55f)

    /** Niveau de flou du fond personnalisé (0 = image nette, défaut). */
    val wallpaperBlur: StateFlow<Float> = settingsRepository.wallpaperBlur
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0f)
}