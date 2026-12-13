package com.fostiva.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.ui.theme.BrandPrimary

/** Libellés des 5 bandes (mêmes fréquences que EqualizerManager.BAND_FREQUENCIES_HZ, arrondies pour l'affichage). */
private val BAND_LABELS = listOf("60 Hz", "230 Hz", "910 Hz", "4 kHz", "14 kHz")

/** Plage des curseurs : identique à MAX_GAIN_DB d'EqualizerManager (±15 dB). */
private const val EQ_RANGE_DB = 15f

/**
 * Égaliseur — reste DIRECTEMENT dans la page Préférences (accès immédiat, pas de sous-page).
 *
 * REFONTE : l'en-tête de section et le séparateur sont désormais fournis par [SettingsScreen] (section
 * « Lecture ») ; les 5 bandes passent en lignes pleine largeur (libellé · curseur · valeur) au lieu de
 * 5 curseurs horizontaux écrasés côte à côte ; la fin d'un geste est signalée ([onBandChangeFinished])
 * pour que le journal ne reçoive qu'une ligne par réglage.
 *
 * Fonctionnement inchangé : activer/désactiver, préréglage (liste de EqualizerManager.BUILT_IN_PRESETS),
 * déplacer une bande bascule le préréglage sur « Personnalisé ».
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerSection(
    isEnabled: Boolean,
    selectedPreset: String,
    presets: List<String>,
    bandGains: List<Float>,
    onToggle: (Boolean) -> Unit,
    onPresetSelect: (String) -> Unit,
    onBandChange: (bandIndex: Int, gainDb: Float) -> Unit,
    onBandChangeFinished: (bandIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var presetMenuExpanded by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        SettingsSwitchRow(
            title           = stringResource(R.string.settings_eq_title),
            subtitle        = stringResource(R.string.settings_eq_desc),
            checked         = isEnabled,
            onCheckedChange = onToggle,
        )

        // ── Préréglage ────────────────────────────────────────────────────────
        ExposedDropdownMenuBox(
            expanded = presetMenuExpanded,
            onExpandedChange = { if (isEnabled) presetMenuExpanded = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            OutlinedTextField(
                value = presetLabel(selectedPreset),
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.settings_eq_preset)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetMenuExpanded) },
                enabled = isEnabled,
                modifier = Modifier
                    .menuAnchor()
                    .fillMaxWidth(),
            )
            ExposedDropdownMenu(
                expanded = presetMenuExpanded,
                onDismissRequest = { presetMenuExpanded = false },
            ) {
                presets.forEach { preset: String ->
                    DropdownMenuItem(
                        text = { Text(presetLabel(preset)) },
                        onClick = {
                            onPresetSelect(preset)
                            presetMenuExpanded = false
                        },
                    )
                }
            }
        }

        // ── Bandes ────────────────────────────────────────────────────────────
        bandGains.forEachIndexed { index, gain ->
            EqBandRow(
                label = BAND_LABELS.getOrElse(index) { stringResource(R.string.settings_eq_band, index + 1) },
                gainDb = gain,
                enabled = isEnabled,
                onGainChange = { onBandChange(index, it) },
                onGainChangeFinished = { onBandChangeFinished(index) },
            )
        }
    }
}

@Composable
private fun EqBandRow(
    label: String,
    gainDb: Float,
    enabled: Boolean,
    onGainChange: (Float) -> Unit,
    onGainChangeFinished: () -> Unit,
) {
    val textColor = if (enabled) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else textColor,
            modifier = Modifier.width(56.dp),
        )
        Slider(
            value = gainDb,
            onValueChange = onGainChange,
            onValueChangeFinished = onGainChangeFinished,
            valueRange = -EQ_RANGE_DB..EQ_RANGE_DB,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = BrandPrimary,
                activeTrackColor = BrandPrimary,
            ),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "${if (gainDb >= 0) "+" else ""}${gainDb.toInt()} dB",
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            textAlign = TextAlign.End,
            modifier = Modifier.width(48.dp),
        )
    }
}
/**
 * Nom AFFICHÉ d'un préréglage. Les noms français ("Plat", "Bass Boost"…) sont les IDENTIFIANTS enregistrés dans les
 * préférences et utilisés par EqualizerManager : ils ne changent jamais ; seule leur présentation est traduite.
 */
@Composable
private fun presetLabel(name: String): String = when (name) {
    "Plat" -> stringResource(R.string.eq_preset_flat)
    "Bass Boost" -> stringResource(R.string.eq_preset_bass_boost)
    "Treble" -> stringResource(R.string.eq_preset_treble)
    "Vocal" -> stringResource(R.string.eq_preset_vocal)
    "Classique" -> stringResource(R.string.eq_preset_classical)
    "Personnalisé" -> stringResource(R.string.eq_preset_custom)
    else -> name
}