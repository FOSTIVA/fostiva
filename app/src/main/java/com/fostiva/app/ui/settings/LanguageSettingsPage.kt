package com.fostiva.app.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.ui.common.LanguageDropdown
import com.fostiva.app.viewmodel.SettingsViewModel

/**
 * Fostiva — Préférences › Langue.
 *
 * Menu déroulant des langues disponibles ([com.fostiva.app.i18n.AppLanguage]). Le choix est appliqué
 * IMMÉDIATEMENT : la langue est enregistrée puis l'activité est recréée, toute l'interface (y compris la
 * notification, le widget et Android Auto) repart dans la nouvelle langue.
 *
 * Ajouter une langue n'exige aucune modification de cette page : voir [com.fostiva.app.i18n.AppLanguage].
 */
@Composable
fun LanguageSettingsPage(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val current = remember { LocaleManager.effectiveLanguage(context) }

    SettingsSubPageScaffold(title = stringResource(SettingsPage.LANGUAGE.titleRes), onBack = onBack) {

        SettingsSectionHeader(stringResource(R.string.language_settings_section))
        SettingsHint(stringResource(R.string.language_settings_hint))
        Spacer(Modifier.height(8.dp))

        LanguageDropdown(
            selected = current,
            label = stringResource(R.string.language_field_label),
            onSelected = { language ->
                if (language == current) {
                    viewModel.logAction("Langue", "Même langue re-sélectionnée (${language.code}) : rien à faire.")
                } else {
                    viewModel.logAction("Langue", "Changement demandé depuis les Préférences : ${current.code} → ${language.code}.")
                    LocaleManager.setLanguage(context, language)
                    val activity = context.findActivity()
                    if (activity != null) {
                        viewModel.logAction("Langue", "Recréation de l'activité pour appliquer ${language.code}.")
                        activity.recreate()
                    } else {
                        viewModel.logAction("Langue", "ANOMALIE : aucune Activity trouvée dans le contexte — la langue s'appliquera au prochain démarrage.")
                    }
                }
            },
            onMenuToggled = { open ->
                viewModel.logAction("Langue", "Menu des langues ${if (open) "ouvert" else "fermé"}.")
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        )

        SettingsHint(stringResource(R.string.language_settings_note), modifier = Modifier.padding(top = 4.dp))
    }
}

/** Remonte la chaîne de ContextWrapper jusqu'à l'Activity (le contexte Compose peut être enveloppé). */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}