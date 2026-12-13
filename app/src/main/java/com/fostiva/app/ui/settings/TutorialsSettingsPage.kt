package com.fostiva.app.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.viewmodel.TutorialViewModel

/**
 * Fostiva — Préférences › Tutoriels.
 *
 * Trois blocs :
 *  1. PARCOURS GUIDÉS : reprendre là où on s'est arrêté (si un parcours a été interrompu), tour rapide, tour complet ;
 *  2. CHAPITRES : chaque chapitre du catalogue ([com.fostiva.app.tutorial.TutorialCatalog]) est rejouable seul, avec la
 *     pastille « Nouveau » tant qu'il n'a pas été vu (ou si sa révision a augmenté).
 *
 * La liste vient du catalogue : ajouter un tuto ne demande AUCUNE modification de cette page. Le parcours s'affiche par-dessus
 * l'app (voir TutorialHost) ; chaque appui est écrit dans le fichier de logs (catégorie TUTORIAL).
 */
@Composable
fun TutorialsSettingsPage(
    onBack: () -> Unit,
    viewModel: TutorialViewModel = hiltViewModel(),
) {
    val seen by viewModel.seen.collectAsState()
    val resume by viewModel.resume.collectAsState()
    val source = "Préférences › Tutoriels"

    SettingsSubPageScaffold(title = stringResource(SettingsPage.TUTORIALS.titleRes), onBack = onBack) {
        SettingsSectionHeader(stringResource(R.string.tutorial_settings_tours_header))

        resume?.let { r ->
            TourRow(
                title = R.string.tutorial_settings_resume_title,
                description = stringResource(R.string.tutorial_settings_resume_desc, stringResource(r.chapter.titleRes)),
                actionRes = R.string.tutorial_settings_continue,
                style = TourButtonStyle.PRIMARY,
                onClick = { viewModel.resumeLast() },
            )
        }
        TourRow(
            title = R.string.tutorial_settings_quick_title,
            description = stringResource(R.string.tutorial_settings_quick_desc),
            actionRes = R.string.tutorial_settings_start,
            style = if (resume == null) TourButtonStyle.PRIMARY else TourButtonStyle.TONAL,
            onClick = { viewModel.startQuick(source) },
        )
        TourRow(
            title = R.string.tutorial_settings_full_title,
            description = stringResource(R.string.tutorial_settings_full_desc),
            actionRes = R.string.tutorial_settings_start,
            style = TourButtonStyle.TONAL,
            onClick = { viewModel.startFull(source) },
        )

        SettingsDivider()

        SettingsSectionHeader(stringResource(R.string.settings_tutorials_library_title))
        SettingsHint(stringResource(R.string.settings_tutorials_library_desc))

        viewModel.chapters.forEach { chapter ->
            val isNew = seen?.let { (it[chapter.id] ?: 0) < chapter.revision } ?: false
            ChapterReplayRow(
                title = stringResource(chapter.titleRes),
                summary = stringResource(chapter.summaryRes),
                isNew = isNew,
                onReplay = { viewModel.startChapter(chapter.id, source) },
            )
        }
    }
}

private enum class TourButtonStyle { PRIMARY, TONAL }

@Composable
private fun TourRow(
    @StringRes title: Int,
    description: String,
    @StringRes actionRes: Int,
    style: TourButtonStyle,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        when (style) {
            TourButtonStyle.PRIMARY -> Button(onClick = onClick) { Text(stringResource(actionRes)) }
            TourButtonStyle.TONAL -> FilledTonalButton(onClick = onClick) { Text(stringResource(actionRes)) }
        }
    }
}

@Composable
private fun ChapterReplayRow(title: String, summary: String, isNew: Boolean, onReplay: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (isNew) {
                    Spacer(Modifier.width(8.dp))
                    SettingsPill(stringResource(R.string.tutorial_chapter_new))
                }
            }
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        OutlinedButton(onClick = onReplay) { Text(stringResource(R.string.settings_tutorials_replay)) }
    }
}