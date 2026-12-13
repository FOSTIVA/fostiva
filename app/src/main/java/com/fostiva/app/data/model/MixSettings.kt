package com.fostiva.app.data.model

import androidx.annotation.StringRes
import com.fostiva.app.R

/**
 * Réglage « Transitions entre les morceaux » (remplace l'ancien booléen mixEnabled).
 *  - [OFF]     : aucune transition, enchaînement brut.
 *  - [CLASSIC] : fondu classique, SANS chevauchement (A baisse puis B monte) : le plus simple et le plus fiable.
 *  - [FMIX]    : F-Mix (« Flop Mix ») — mixage DJ pré-rendu (PCM exact) en mode DJ IA ; fondu classique partout ailleurs
 *                et en cas de repli (morceau non prêt, appareil trop faible…).
 */
// [label] : nom FRANÇAIS réservé aux logs ; [labelRes] : libellé affiché (traduit).
enum class MixMode(val label: String, @StringRes val labelRes: Int) {
    OFF("Sans transitions", R.string.mix_mode_off),
    CLASSIC("Fondu classique", R.string.mix_mode_classic),
    FMIX("F-Mix", R.string.mix_mode_fmix);

    companion object {
        fun fromStored(s: String?): MixMode = entries.firstOrNull { it.name == s } ?: CLASSIC
    }
}

/** Audace du F-Mix (longueur des mixes, étirement de tempo toléré, superposition des médiums, gabarits autorisés). */
// [label] : nom FRANÇAIS réservé aux logs ; [labelRes] : libellé affiché (traduit).
enum class FMixIntensity(val label: String, @StringRes val labelRes: Int) {
    DOUX("Doux", R.string.fmix_intensity_gentle),
    NORMAL("Normal", R.string.fmix_intensity_normal),
    AUDACIEUX("Audacieux", R.string.fmix_intensity_bold);

    companion object {
        fun fromStored(s: String?): FMixIntensity = entries.firstOrNull { it.name == s } ?: NORMAL
    }
}