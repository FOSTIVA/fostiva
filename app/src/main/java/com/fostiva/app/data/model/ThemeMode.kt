package com.fostiva.app.data.model

import androidx.annotation.StringRes
import com.fostiva.app.R

/**
 * Réglage « Thème » (Préférences › Apparence).
 *  - [SYSTEM] : suit le thème de l'appareil (défaut) ;
 *  - [LIGHT]  : toujours clair ;
 *  - [DARK]   : toujours sombre.
 * [label] : nom FRANÇAIS réservé aux logs ; [labelRes] : libellé affiché (traduit).
 * Persisté par son [name] dans [com.fostiva.app.data.prefs.UserPreferences].
 */
enum class ThemeMode(val label: String, @StringRes val labelRes: Int) {
    SYSTEM("Système", R.string.theme_system),
    LIGHT("Clair", R.string.theme_light),
    DARK("Sombre", R.string.theme_dark);

    companion object {
        fun fromStored(s: String?): ThemeMode = entries.firstOrNull { it.name == s } ?: SYSTEM
    }
}