package com.fostiva.app.data.model

import androidx.annotation.StringRes
import com.fostiva.app.R

/**
 * Réglage « Fond de la page Lecture et du widget » (Préférences › Apparence).
 *
 * Ne concerne QUE la page Lecture et le widget. Le fond d'écran personnalisé, lui, s'affiche sur les pages
 * Audio, Playlists et Préférences dès qu'une image est choisie, quel que soit ce mode.
 *
 *  - [DYNAMIC_FULL]     : pochette floutée si elle existe, sinon scène animée « spotlights » (défaut) ;
 *  - [DYNAMIC_ART_ONLY] : pochette floutée si elle existe, sinon le fond personnalisé (ou le fond de base) ;
 *  - [WALLPAPER_ONLY]   : toujours le fond personnalisé (ou le fond de base s'il n'y en a pas) ;
 *  - [NONE]             : aucun fond (couleur unie ; sur le widget : logo et couleur unie).
 * [label] / [description] : textes FRANÇAIS réservés aux logs ; [labelRes] / [descriptionRes] : textes affichés (traduits).
 * Persisté par son [name] dans [com.fostiva.app.data.prefs.UserPreferences].
 */
enum class BackgroundMode(
    val label: String,
    val description: String,
    @StringRes val labelRes: Int,
    @StringRes val descriptionRes: Int,
) {
    DYNAMIC_FULL("Dynamique complet", "Pochette floutée, ou scène lumineuse animée quand il n'y en a pas",
        R.string.background_mode_dynamic_full, R.string.background_mode_dynamic_full_desc),
    DYNAMIC_ART_ONLY("Pochettes uniquement", "Pochette floutée ; sans pochette, votre fond personnalisé",
        R.string.background_mode_art_only, R.string.background_mode_art_only_desc),
    WALLPAPER_ONLY("Fond personnalisé", "Toujours votre image, jamais de fond dynamique",
        R.string.background_mode_wallpaper_only, R.string.background_mode_wallpaper_only_desc),
    NONE("Aucun", "Couleur unie, sans effet",
        R.string.background_mode_none, R.string.background_mode_none_desc);

    companion object {
        fun fromStored(s: String?): BackgroundMode = entries.firstOrNull { it.name == s } ?: DYNAMIC_FULL
    }
}