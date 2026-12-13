package com.fostiva.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.viewmodel.SettingsViewModel

/**
 * Fostiva — Préférences › Reprise de la lecture.
 *
 *  - « Mémoriser le mode d'écoute » (activé par défaut) : Linéaire / Shuffle / DJ IA retrouvé au lancement
 *    (la répétition n'est jamais mémorisée) ;
 *  - « Mémoriser le dernier morceau » (désactivé par défaut) : ▶ du widget ou de la page Lecture reprend le morceau
 *    mémorisé à sa position ; sinon (ou si le réglage est désactivé) un favori au hasard, à défaut un morceau au hasard.
 *
 * Le morceau mémorisé n'est chargé nulle part au lancement : il n'influence donc le DJ IA que si l'utilisateur appuie sur ▶.
 */
@Composable
fun PlaybackMemorySettingsPage(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val rememberMode by viewModel.rememberListenMode.collectAsState()
    val rememberSong by viewModel.rememberLastSong.collectAsState()

    SettingsSubPageScaffold(title = stringResource(SettingsPage.PLAYBACK_MEMORY.titleRes), onBack = onBack) {

        SettingsSectionHeader(stringResource(R.string.settings_memory_section_mode))
        SettingsSwitchRow(
            title    = stringResource(R.string.settings_memory_mode_title),
            subtitle = stringResource(R.string.settings_memory_mode_desc),
            checked  = rememberMode,
            onCheckedChange = viewModel::setRememberListenMode,
        )

        SettingsDivider()

        SettingsSectionHeader(stringResource(R.string.settings_memory_section_song))
        SettingsSwitchRow(
            title    = stringResource(R.string.settings_memory_song_title),
            subtitle = stringResource(R.string.settings_memory_song_desc),
            checked  = rememberSong,
            onCheckedChange = viewModel::setRememberLastSong,
        )
        Spacer(Modifier.height(4.dp))
        SettingsHint(stringResource(R.string.settings_memory_play_rule))
    }
}