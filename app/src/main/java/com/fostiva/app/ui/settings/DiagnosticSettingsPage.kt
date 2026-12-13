package com.fostiva.app.ui.settings

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.util.LegalIdentity
import com.fostiva.app.viewmodel.DiagnosticViewModel
import kotlinx.coroutines.launch

/**
 * Fostiva — Préférences › Aide et diagnostic.
 *
 * NOUVEAU FICHIER. Un bouton prépare un e-mail à l'adresse du support avec :
 *  - une zone à compléter par l'utilisateur (le message prérempli) ;
 *  - les journaux des 3 derniers jours en pièce jointe (archive ZIP) ;
 *  - les informations techniques de base (version de Fostiva, Android, modèle, langue) dans le texte, visibles et modifiables.
 * Rien n'est envoyé automatiquement : l'utilisateur relit et envoie lui-même. Une ligne permet d'effacer les journaux.
 * Style : composants communs des préférences ([SettingsNoteCard], [SettingsInfoRow]…).
 */
@Composable
fun DiagnosticSettingsPage(
    onBack: () -> Unit,
    viewModel: DiagnosticViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stats by viewModel.stats.collectAsState()
    val busy by viewModel.busy.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.onPageOpened() }

    val noMailText = stringResource(R.string.diag_no_mail_app, LegalIdentity.CONTACT_EMAIL)
    val prepareErrorText = stringResource(R.string.diag_prepare_error, LegalIdentity.CONTACT_EMAIL)
    val clearedText = stringResource(R.string.diag_clear_done)

    SettingsSubPageScaffold(title = stringResource(SettingsPage.DIAGNOSTIC.titleRes), onBack = onBack) {

        SettingsNoteCard(
            text = stringResource(R.string.diag_intro, LegalIdentity.CONTACT_EMAIL),
            modifier = Modifier.padding(top = 8.dp),
        )

        // ── Ce qui sera joint ─────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.diag_attach_title))
        SettingsHint(stringResource(R.string.diag_attach_body))

        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                scope.launch {
                    val intent = viewModel.prepareMail()
                    if (intent == null) {
                        Toast.makeText(context, prepareErrorText, Toast.LENGTH_LONG).show()
                    } else {
                        val error = runCatching { context.startActivity(intent) }.exceptionOrNull()
                        viewModel.onMailLaunched(error == null, error)
                        if (error != null) Toast.makeText(context, noMailText, Toast.LENGTH_LONG).show()
                    }
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Mail, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(stringResource(if (busy) R.string.diag_preparing else R.string.diag_action_send))
            }
        }

        // ── Vos journaux ──────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.diag_logs_title))
        SettingsInfoRow(
            label = stringResource(R.string.diag_logs_row_label),
            value = stringResource(R.string.diag_logs_row_value, stats.fileCount, Formatter.formatShortFileSize(context, stats.totalBytes)),
        )
        SettingsDivider()
        SettingsInfoRow(
            label = stringResource(R.string.diag_clear_row),
            value = stringResource(R.string.diag_clear_action),
            onClick = { confirmClear = true },
        )
        SettingsHint(stringResource(R.string.diag_clear_hint))
        Spacer(Modifier.height(24.dp))
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.diag_clear_confirm_title)) },
            text = { Text(stringResource(R.string.diag_clear_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clearLogs()
                    Toast.makeText(context, clearedText, Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}