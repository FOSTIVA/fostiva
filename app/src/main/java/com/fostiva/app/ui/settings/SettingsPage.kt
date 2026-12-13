package com.fostiva.app.ui.settings

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Copyright
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.SupportAgent
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import com.fostiva.app.R

/**
 * Fostiva — Les sous-pages de Préférences.
 *
 * Chaque valeur est une destination de la pile de navigation unique de FostivaApp
 * (NavEntry.SettingsSubPage) : retour système, rotation et journal fonctionnent donc comme partout ailleurs.
 *
 * ➕ POUR AJOUTER UNE SOUS-PAGE : 1) une valeur ici ; 2) son composable ; 3) la brancher dans [SettingsPageHost] ;
 * 4) une [SettingsNavRow] dans [SettingsScreen].
 *
 * INTERNATIONALISATION : [titleRes] est le titre AFFICHÉ (traduit). [title] reste le nom FRANÇAIS fixe
 * réservé aux logs (le français est la langue des logs, quelle que soit la langue de l'application).
 *
 * Reste DIRECTEMENT dans la page principale (accès immédiat, pas de sous-page) : l'égaliseur et les
 * coordonnées du développeur (section À propos).
 */
enum class SettingsPage(val title: String, @StringRes val titleRes: Int, val icon: ImageVector) {
    LIBRARY("Bibliothèque", R.string.settings_page_library, Icons.Rounded.LibraryMusic),
    DJ_AI("DJ IA", R.string.settings_page_dj_ai, Icons.Rounded.AutoAwesome),
    PERSONALIZATION("Personnalisation et statistiques", R.string.settings_page_personalization, Icons.Rounded.Tune),
    TRANSITIONS("Transitions entre les morceaux", R.string.settings_page_transitions, Icons.Rounded.GraphicEq),
    PLAYBACK_MEMORY("Reprise de la lecture", R.string.settings_page_playback_memory, Icons.Rounded.History),
    APPEARANCE("Apparence", R.string.settings_page_appearance, Icons.Rounded.Palette),
    LANGUAGE("Langue", R.string.settings_page_language, Icons.Rounded.Language),
    PERMISSIONS("Autorisations", R.string.settings_page_permissions, Icons.Rounded.Lock),
    TUTORIALS("Tutoriels", R.string.settings_page_tutorials, Icons.Rounded.School),
    FAQ("FAQ", R.string.settings_page_faq, Icons.Rounded.HelpOutline),
    PRIVACY("Confidentialité", R.string.settings_page_privacy, Icons.Rounded.PrivacyTip),
    // AJOUT — section « Aide » : écrire au support avec les journaux des 3 derniers jours joints automatiquement.
    DIAGNOSTIC("Aide et diagnostic", R.string.settings_page_diagnostic, Icons.Rounded.SupportAgent),
    // AJOUT — section « Informations légales » : crédits (créateurs, modèles d'IA, bibliothèques) et licences.
    CREDITS("Crédits et licences", R.string.settings_page_credits, Icons.Rounded.Copyright),
    // AJOUT — section « Outils externes » : lien optionnel vers un site tiers. Désactivé par défaut ; la ligne n'apparaît dans
    // les Préférences que si la fonction est compilée (drapeau de compilation, voir externaltools/ExternalTools.kt).
    EXTERNAL_TOOLS("Outils externes", R.string.settings_page_external_tools, Icons.Rounded.Link),
}