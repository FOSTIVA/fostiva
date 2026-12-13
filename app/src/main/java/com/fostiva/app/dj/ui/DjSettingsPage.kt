package com.fostiva.app.dj.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.dj.analysis.DjReadiness
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.ui.settings.SettingsDivider
import com.fostiva.app.ui.settings.SettingsHint
import com.fostiva.app.ui.settings.SettingsInfoRow
import com.fostiva.app.ui.settings.SettingsLabel
import com.fostiva.app.ui.settings.SettingsNoteCard
import com.fostiva.app.ui.settings.SettingsPage
import com.fostiva.app.ui.settings.SettingsSectionHeader
import com.fostiva.app.ui.settings.SettingsSwitchRow
import com.fostiva.app.ui.settings.SettingsSubPageScaffold

/**
 * Fostiva — Préférences › DJ (sous-page).
 *
 * Remplace l'ancienne carte [DjSettingsSection] : progression de l'analyse de la bibliothèque, état réel
 * des tâches système, bouton de relance et chemin des logs détaillés. La réinitialisation de la
 * personnalisation n'est plus ici : elle vit dans « Personnalisation et statistiques ».
 *
 * ÉVOLUTION : en tête de page, un encadré repliable « Comment fonctionne le DJ ? » explique ce qu'est réellement le DJ
 * (tout sur le téléphone ; petits modèles d'IA ouverts d'une université ; système de décision mathématique de Fostiva).
 *
 * Seul point d'entrée UI du module dj/ dans les Préférences (isolation, voir PLAN_DJ_AI_Fostiva.md §0.1).
 */
@Composable
fun DjSettingsPage(
    onBack: () -> Unit,
    viewModel: DjSettingsViewModel = hiltViewModel(),
) {
    val progress by viewModel.progress.collectAsState()
    val workManagerStatus by viewModel.workManagerStatus.collectAsState()
    val shuffleWorkManagerStatus by viewModel.shuffleWorkManagerStatus.collectAsState()
    val chargingAnalysis by viewModel.chargingAnalysis.collectAsState()

    SettingsSubPageScaffold(title = stringResource(SettingsPage.DJ_AI.titleRes), onBack = onBack) {

        // ── Comment fonctionne le DJ ? ────────────────────────────────────────
        DjAboutSection(onToggled = viewModel::logAboutToggled)
        SettingsDivider()

        // ── État de l'analyse ─────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_dj_section_analysis))
        // REVUE DE STABILITÉ : « en cours » = travaille VRAIMENT. Worker en attente du retour en arrière-plan (application visible) =
        // « en pause » et le bouton « Forcer » reste utilisable (avant : « Analyse en cours… » + bouton bloqué alors que rien ne progressait).
        val working = progress.isRunning && !progress.isWaitingForBackground
        val statusText = stringResource(
            when {
                progress.isReady -> R.string.settings_dj_status_ready
                progress.isSuspended -> R.string.settings_dj_status_suspended
                working -> R.string.settings_dj_status_analyzing
                progress.librarySize == 0 -> R.string.settings_dj_status_waiting_library
                else -> R.string.settings_dj_status_paused
            },
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
        ) {
            Text(text = statusText, style = MaterialTheme.typography.bodyLarge)
            if (working) {
                Spacer(Modifier.width(10.dp))
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BrandPrimary)
            }
        }
        LinearProgressIndicator(
            progress = progress.fraction,
            color = BrandPrimary,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(8.dp),
        )
        Spacer(Modifier.height(6.dp))
        SettingsHint(
            stringResource(R.string.settings_dj_progress, progress.analyzedCount, progress.librarySize) +
                    (if (progress.indexedCount > 0) stringResource(R.string.settings_dj_progress_indexed, progress.indexedCount) else "") +
                    // Morceaux traités mais inutilisables : expliquent pourquoi « analysés » n'atteint pas toujours la bibliothèque entière.
                    (if (progress.skippedCount > 0) stringResource(R.string.settings_dj_progress_skipped, progress.skippedCount) else ""),
        )
        if (!progress.isReady && progress.librarySize > 0) {
            SettingsNoteCard(
                text = stringResource(R.string.settings_dj_threshold, DjReadiness.requiredAnalyzed(progress.librarySize)),
            )
        }

        SettingsDivider()

        // ── Tâches système ────────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_dj_section_tasks))
        SettingsInfoRow(stringResource(R.string.settings_dj_task_ai_analysis), workManagerStatus.asString())
        SettingsInfoRow(stringResource(R.string.settings_dj_task_tempo_key), shuffleWorkManagerStatus.asString())
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { viewModel.forceAnalysisNow() },
            enabled = !working,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            Text(stringResource(if (working) R.string.settings_dj_status_analyzing else R.string.settings_dj_force_analysis))
        }

        SettingsDivider()

        // ── Analyse pendant la charge ─────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_dj_section_charging))
        SettingsSwitchRow(
            title = stringResource(R.string.settings_dj_charging_title),
            subtitle = stringResource(R.string.settings_dj_charging_desc),
            checked = chargingAnalysis,
            onCheckedChange = viewModel::setChargingAnalysis,
        )

        SettingsDivider()

        // ── Diagnostic ────────────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_dj_section_diagnostics))
        SettingsHint(stringResource(R.string.settings_dj_logs_path, viewModel.logsDirectoryPath))
    }
}

/** Encadré repliable (fermé par défaut) : ce qu'est réellement le DJ, en trois points honnêtes et courts. */
@Composable
private fun DjAboutSection(onToggled: (opened: Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                expanded = !expanded
                onToggled(expanded)
            }
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_dj_about_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = stringResource(if (expanded) R.string.settings_faq_fold else R.string.settings_faq_unfold),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (expanded) {
        AboutCard(Icons.Rounded.PhoneAndroid, R.string.settings_dj_about_local_title, R.string.settings_dj_about_local)
        AboutCard(Icons.Rounded.AutoAwesome, R.string.settings_dj_about_models_title, R.string.settings_dj_about_models)
        AboutCard(Icons.Rounded.Tune, R.string.settings_dj_about_decisions_title, R.string.settings_dj_about_decisions)
    }
}

@Composable
private fun AboutCard(icon: androidx.compose.ui.graphics.vector.ImageVector, titleRes: Int, textRes: Int) {
    SettingsLabel(stringResource(titleRes))
    SettingsNoteCard(text = stringResource(textRes), icon = icon)
}