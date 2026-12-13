package com.fostiva.app.ui.settings

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.scanner.MediaStoreScanner
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.viewmodel.SettingsViewModel
import kotlinx.coroutines.flow.Flow
import java.text.DateFormat
import java.util.Date

/**
 * Fostiva — Préférences › Bibliothèque.
 *
 * Remplace l'ancienne section « Analyse de la bibliothèque » (ScanSettingsSection) :
 *  - plus d'ajout de dossiers à inclure (l'APK explore tout le stockage) ;
 *  - on peut toujours EXCLURE des dossiers de la bibliothèque ;
 *  - la durée minimale agit réellement sur le scan (avant : slider factice) ;
 *  - l'analyse au démarrage est enfin réglable ;
 *  - les formats pris en charge sont affichés à titre d'information (aucun réglage).
 *
 * Les changements qui n'agissent qu'au scan (exclusions, durée) déclenchent un bandeau
 * « modifications en attente » avec un bouton pour analyser tout de suite.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibrarySettingsPage(
    onBack: () -> Unit,
    onOpenFolderPicker: () -> Unit,
    folderPickerEvents: Flow<Uri?>,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    // Dossier choisi dans le sélecteur système → exclu de la bibliothèque
    LaunchedEffect(folderPickerEvents) {
        folderPickerEvents.collect { uri -> if (uri != null) viewModel.onFolderPicked(uri) }
    }
    // Statistiques fraîches à chaque ouverture
    LaunchedEffect(Unit) { viewModel.refreshLibraryStats() }

    val isScanning       by viewModel.isRescanning.collectAsState()
    val scanProgress     by viewModel.scanProgress.collectAsState()
    val pendingRescan    by viewModel.pendingRescan.collectAsState()
    val stats            by viewModel.libraryStats.collectAsState()
    val lastScan         by viewModel.lastScanTimestamp.collectAsState()
    val autoScan         by viewModel.autoScanEnabled.collectAsState()
    val minDurationSec   by viewModel.minDurationSec.collectAsState()
    val excludedFolders  by viewModel.excludedFolders.collectAsState()
    val confirmDelete    by viewModel.confirmBeforeDelete.collectAsState()

    SettingsSubPageScaffold(title = stringResource(SettingsPage.LIBRARY.titleRes), onBack = onBack) {

        // ── Analyse ───────────────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_library_section_scan))
        SettingsInfoRow(stringResource(R.string.settings_library_tracks_in_library), stats.total.toString())
        if (stats.missing > 0) {
            SettingsInfoRow(stringResource(R.string.settings_library_tracks_missing), stats.missing.toString())
        }
        SettingsInfoRow(
            stringResource(R.string.settings_library_last_scan),
            if (lastScan > 0L) DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(lastScan))
            else stringResource(R.string.value_never),
        )
        SettingsSwitchRow(
            title    = stringResource(R.string.settings_library_scan_on_start),
            subtitle = stringResource(R.string.settings_library_scan_on_start_desc),
            checked  = autoScan,
            onCheckedChange = viewModel::setAutoScan,
        )

        if (pendingRescan && !isScanning) {
            SettingsNoteCard(
                text = stringResource(R.string.settings_library_changes_pending),
                icon = Icons.Rounded.Sync,
                container = MaterialTheme.colorScheme.primaryContainer,
            ) {
                TextButton(onClick = viewModel::triggerForcedRescan) { Text(stringResource(R.string.settings_library_scan_now)) }
            }
        }

        Spacer(Modifier.height(8.dp))
        if (isScanning) {
            val progress = scanProgress
            if (progress != null) {
                LinearProgressIndicator(
                    progress = progress,
                    color = BrandPrimary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                )
            } else {
                LinearProgressIndicator(
                    color = BrandPrimary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        Button(
            onClick = viewModel::triggerForcedRescan,
            enabled = !isScanning,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            Text(stringResource(if (isScanning) R.string.settings_library_scanning else R.string.settings_library_scan_now))
        }

        SettingsDivider()

        // ── Durée minimale ────────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_library_min_duration))
        var sliderValue by remember(minDurationSec) { mutableFloatStateOf(minDurationSec.toFloat()) }
        val shown = sliderValue.toInt()
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Text(
                text = if (shown == 0) stringResource(R.string.settings_library_min_duration_none) else stringResource(R.string.settings_library_min_duration_value, shown),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = stringResource(R.string.settings_library_min_duration_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = sliderValue,
            onValueChange = { sliderValue = (it / 5f).toInt() * 5f },
            onValueChangeFinished = { viewModel.setMinDurationSec(sliderValue.toInt()) },
            valueRange = 0f..120f,
            steps = 23,
            colors = SliderDefaults.colors(thumbColor = BrandPrimary, activeTrackColor = BrandPrimary),
            modifier = Modifier.padding(horizontal = 20.dp),
        )

        SettingsDivider()

        // ── Dossiers exclus ───────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_library_excluded_folders))
        SettingsHint(
            stringResource(R.string.settings_library_excluded_folders_desc),
        )
        Spacer(Modifier.height(8.dp))
        if (excludedFolders.isEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Rounded.FolderOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.settings_library_no_excluded_folder), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            excludedFolders.forEach { path ->
                ExcludedFolderRow(path = path, onRemove = { viewModel.removeExcludedFolder(path) })
            }
        }
        OutlinedButton(
            onClick = onOpenFolderPicker,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_library_exclude_folder))
        }

        SettingsDivider()

        // ── Suppression de fichiers ──────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_library_section_deletion))
        SettingsSwitchRow(
            title = stringResource(R.string.settings_library_confirm_delete),
            subtitle = stringResource(R.string.settings_library_confirm_delete_desc),
            checked = confirmDelete,
            onCheckedChange = viewModel::setConfirmBeforeDelete,
        )
        SettingsHint(stringResource(R.string.settings_library_confirm_delete_note))

        SettingsDivider()

        // ── Formats pris en charge (information) ─────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_library_section_formats))
        SettingsHint(stringResource(R.string.settings_library_formats_desc))
        Spacer(Modifier.height(8.dp))
        SettingsLabel(stringResource(R.string.settings_library_formats_music))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 20.dp),
        ) {
            MediaStoreScanner.SUPPORTED_EXTENSIONS.forEach { SettingsPill(it.uppercase()) }
        }
        Spacer(Modifier.height(14.dp))
        SettingsLabel(stringResource(R.string.settings_library_formats_playlists))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 20.dp),
        ) {
            (PLAYLIST_FORMATS + stringResource(R.string.settings_library_format_fostiva_pack)).forEach { SettingsPill(it) }
        }
        Spacer(Modifier.height(14.dp))
        SettingsHint(stringResource(R.string.settings_library_offline_note))
    }
}

/** Formats de playlist gérés par la portabilité (voir portability/ : M3uCodec, PlaylistTextFormats, PlaylistPackFormat). */
private val PLAYLIST_FORMATS = listOf("M3U", "M3U8", "PLS", "XSPF")

@Composable
private fun ExcludedFolderRow(path: String, onRemove: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = path.substringAfterLast('/').ifBlank { path },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = path,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.settings_library_restore_folder))
        }
    }
}