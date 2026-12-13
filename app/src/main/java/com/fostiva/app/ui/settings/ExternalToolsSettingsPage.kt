package com.fostiva.app.ui.settings

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.externaltools.ExternalTools
import com.fostiva.app.externaltools.ExternalToolsViewModel

/**
 * Fostiva — Préférences › Outils externes.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER (voir [ExternalTools] pour le principe et le drapeau de compilation)
 * ════════════════════════════════════════════════════════════════════
 *  - DÉSACTIVÉ PAR DÉFAUT, et seulement ici : jamais sur un écran principal.
 *  - Activer = fenêtre de consentement : mêmes notices que sur la page, case à cocher DÉCOCHÉE, bouton Annuler. Le choix est
 *    mémorisé (avec sa date) et se retire d'un geste avec l'interrupteur.
 *  - Ton neutre et factuel : aucun nom de marque, aucune promesse, aucun tutoriel. Le nom du site n'est affiché que sous la
 *    forme de son nom d'hôte, au moment d'ouvrir.
 */
@Composable
fun ExternalToolsSettingsPage(
    onBack: () -> Unit,
    viewModel: ExternalToolsViewModel = hiltViewModel(),
) {
    val consentAt by viewModel.consentAt.collectAsState()
    val enabled = consentAt > 0L
    var showConsent by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val noBrowserText = stringResource(R.string.settings_external_tools_no_browser)

    LaunchedEffect(Unit) { viewModel.onPageOpened() }

    SettingsSubPageScaffold(title = stringResource(SettingsPage.EXTERNAL_TOOLS.titleRes), onBack = onBack) {

        SettingsSectionHeader(stringResource(R.string.settings_section_external_tools))
        SettingsHint(stringResource(R.string.settings_external_tools_intro))
        SettingsSwitchRow(
            title    = stringResource(R.string.settings_external_tools_toggle),
            subtitle = stringResource(R.string.settings_external_tools_toggle_desc),
            checked  = enabled,
            onCheckedChange = { wanted ->
                if (wanted) { viewModel.onConsentDialogShown(); showConsent = true } else viewModel.withdrawConsent()
            },
        )

        if (enabled) {
            SettingsDivider()
            SettingsInfoRow(
                label   = stringResource(R.string.settings_external_tools_open),
                value   = ExternalTools.host,
                onClick = {
                    val ok = ExternalTools.open(context)
                    viewModel.onOpenRequested(ok)
                    if (!ok) Toast.makeText(context, noBrowserText, Toast.LENGTH_SHORT).show()
                },
            )
            SettingsHint(stringResource(R.string.settings_external_tools_open_desc))
        }

        SettingsDivider()
        SettingsSectionHeader(stringResource(R.string.settings_external_tools_notes_title))
        ExternalToolsNotes()
    }

    if (showConsent) {
        var understood by remember { mutableStateOf(false) }   // jamais pré-cochée
        AlertDialog(
            onDismissRequest = { showConsent = false; viewModel.onConsentDialogDismissed() },
            title = { Text(stringResource(R.string.settings_external_tools_consent_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    NoteTexts()
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { understood = !understood },
                    ) {
                        Checkbox(checked = understood, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.settings_external_tools_consent_check),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = understood,
                    onClick = { showConsent = false; viewModel.grantConsent() },
                ) { Text(stringResource(R.string.settings_external_tools_consent_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showConsent = false; viewModel.onConsentDialogDismissed() }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/** Les cinq notices, dans la page (chacune avec les marges des autres textes d'aide). */
@Composable
private fun ExternalToolsNotes() {
    SettingsHint(stringResource(R.string.settings_external_tools_note_independent))
    SettingsHint(stringResource(R.string.settings_external_tools_note_terms))
    SettingsHint(stringResource(R.string.settings_external_tools_note_responsibility))
    SettingsHint(stringResource(R.string.settings_external_tools_note_nodata))
    SettingsHint(stringResource(R.string.settings_external_tools_note_removal))
}

/** Les mêmes cinq notices dans la fenêtre de consentement. */
@Composable
private fun NoteTexts() {
    listOf(
        R.string.settings_external_tools_note_independent,
        R.string.settings_external_tools_note_terms,
        R.string.settings_external_tools_note_responsibility,
        R.string.settings_external_tools_note_nodata,
        R.string.settings_external_tools_note_removal,
    ).forEach {
        Text(
            text = stringResource(it),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
}