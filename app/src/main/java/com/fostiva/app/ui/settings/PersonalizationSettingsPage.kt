package com.fostiva.app.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.dj.ui.DjSettingsViewModel
import com.fostiva.app.viewmodel.SettingsViewModel

/**
 * Fostiva — Préférences › Personnalisation et statistiques.
 *
 * Section à part entière. Pour l'instant : la réinitialisation de la personnalisation apprise par le
 * DJ IA (déplacée depuis l'ancienne carte DJ IA), avec confirmation car l'action est irréversible.
 *
 * ➕ PRÊTE À ACCUEILLIR de nouvelles fonctionnalités : ajouter une section sous « Statistiques » ci-dessous
 * (options de la page Statistiques, durée de conservation de l'historique d'écoute, etc.).
 */
@Composable
fun PersonalizationSettingsPage(
    onBack: () -> Unit,
    djViewModel: DjSettingsViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    var confirmReset by remember { mutableStateOf(false) }

    val resetDoneText = stringResource(R.string.settings_personalization_reset_done)
    SettingsSubPageScaffold(title = stringResource(SettingsPage.PERSONALIZATION.titleRes), onBack = onBack) {

        SettingsSectionHeader(stringResource(R.string.settings_personalization_title))
        SettingsHint(stringResource(R.string.settings_personalization_desc))
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                settingsViewModel.logAction("Personnalisation", "Bouton « Réinitialiser la personnalisation » appuyé — confirmation demandée.")
                confirmReset = true
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            Text(stringResource(R.string.settings_personalization_reset))
        }

        SettingsDivider()

        SettingsSectionHeader(stringResource(R.string.settings_personalization_stats_title))
        SettingsHint(stringResource(R.string.settings_personalization_stats_desc))
        // ➕ Futures options de personnalisation / statistiques ici.
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = {
                settingsViewModel.logAction("Personnalisation", "Réinitialisation ANNULÉE (fenêtre fermée).")
                confirmReset = false
            },
            title = { Text(stringResource(R.string.settings_personalization_reset_confirm_title)) },
            text = { Text(stringResource(R.string.settings_personalization_reset_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    djViewModel.resetPersonalization()
                    Toast.makeText(context, resetDoneText, Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.action_reset)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    settingsViewModel.logAction("Personnalisation", "Réinitialisation ANNULÉE par l'utilisateur.")
                    confirmReset = false
                }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}