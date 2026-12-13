package com.fostiva.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.data.model.MixMode
import com.fostiva.app.dj.transition.MixAvailability
import com.fostiva.app.viewmodel.SettingsViewModel

/**
 * Fostiva — Préférences › Transitions entre les morceaux (ex- « MixSettingsSection », désormais sous-page).
 *
 *  - 3 choix : Sans transitions / Fondu classique / F-Mix ;
 *  - F-Mix est grisé, avec la raison en sous-titre, si l'appareil ne peut pas le faire tourner correctement
 *    ou s'il a été suspendu (garde appareil : mieux vaut le dire que produire des accrocs) ;
 *  - seulement si F-Mix est choisi, un second sélecteur apparaît : Doux / Normal / Audacieux.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TransitionsSettingsPage(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val mode         by viewModel.mixMode.collectAsState()
    val intensity    by viewModel.fmixIntensity.collectAsState()
    val availability by viewModel.mixAvailability.collectAsState()
    val fmixUnavailable = availability as? MixAvailability.Unavailable

    SettingsSubPageScaffold(title = stringResource(SettingsPage.TRANSITIONS.titleRes), onBack = onBack) {

        SettingsSectionHeader(stringResource(R.string.settings_transitions_mode))
        SettingsHint(
            stringResource(
                when (mode) {
                    MixMode.OFF -> R.string.settings_transitions_off_desc
                    MixMode.CLASSIC -> R.string.settings_transitions_classic_desc
                    MixMode.FMIX -> R.string.settings_transitions_fmix_desc
                },
            ),
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 20.dp),
        ) {
            MixMode.entries.forEach { m ->
                FilterChip(
                    selected = mode == m,
                    onClick = { viewModel.setMixMode(m) },
                    // Une suspension (ou une désactivation due aux seuls plantages) se retente en re-choisissant F-Mix.
                    enabled = m != MixMode.FMIX || fmixUnavailable == null || fmixUnavailable.retryable,
                    label = { Text(stringResource(m.labelRes)) },
                )
            }
        }
        if (fmixUnavailable != null) {
            Spacer(Modifier.height(6.dp))
            // Limite matérielle (non réessayable) : message traduit et commun à toutes les fonctions protégées (la raison détaillée,
            // en français, reste dans les journaux). Suspension ou plantages : on garde la raison précise fournie par la garde.
            if (fmixUnavailable.retryable) {
                SettingsHint(stringResource(R.string.settings_transitions_fmix_unavailable, fmixUnavailable.reason))
            } else {
                SettingsHint(stringResource(R.string.capability_unsupported_message))
            }
            // Le choix « F-Mix » est conservé : en attendant, le fondu classique est utilisé (rien n'est réécrit).
            if (mode == MixMode.FMIX) {
                SettingsHint(stringResource(R.string.settings_transitions_fmix_fallback))
            }
            if (fmixUnavailable.retryable) {
                SettingsHint(stringResource(R.string.settings_transitions_fmix_retry))
            }
        }

        if (mode == MixMode.FMIX) {
            SettingsDivider()
            SettingsSectionHeader(stringResource(R.string.settings_transitions_intensity))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                FMixIntensity.entries.forEach { i ->
                    FilterChip(
                        selected = intensity == i,
                        onClick = { viewModel.setFmixIntensity(i) },
                        label = { Text(stringResource(i.labelRes)) },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(
                    when (intensity) {
                        FMixIntensity.DOUX -> R.string.settings_transitions_gentle_desc
                        FMixIntensity.NORMAL -> R.string.settings_transitions_normal_desc
                        FMixIntensity.AUDACIEUX -> R.string.settings_transitions_bold_desc
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}