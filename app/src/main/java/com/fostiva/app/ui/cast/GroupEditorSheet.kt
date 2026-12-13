package com.fostiva.app.ui.cast

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.data.model.SpeakerGroup
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.ui.common.FostivaBottomSheet


/**
 * Fostiva — GroupEditorSheet v3
 *
 * v3 — PORTS GROUPABLES + ENTRÉE AUX
 *  - Les Ports sont proposés comme n'importe quelle sortie (mention « Port · sortie ligne »).
 *  - [description] : texte explicatif sous le titre (utilisé pour l'entrée Aux).
 *  - [showCoordinatorHint] : désactivé pour l'entrée Aux (le coordinateur est le Port, pas la 1re enceinte).
 *  - [minSelected] peut valoir 0 (entrée Aux sur le Port seul).
 *  - L'indication « Quittera son groupe actuel » reste affichée dans tous les modes.
 *
 * Fostiva — GroupEditorSheet v2
 *
 * Feuille modale pour CRÉER un groupe, le MODIFIER, ou choisir les enceintes qui joueront
 * l'ENTRÉE AUX d'un Port (même composant, textes différents).
 *
 * v2 :
 *  - CORRECTION : en édition, le coordinateur n'était pas présélectionné (seuls les membres l'étaient).
 *  - CORRECTION : le curseur de volume était initialisé avec une valeur 0–1 sur une échelle 0–100.
 *  - Le volume du groupe démarre à la MOYENNE des volumes des enceintes sélectionnées et n'est
 *    appliqué que si l'utilisateur touche le curseur (sinon null : les volumes actuels sont conservés).
 *  - L'ORDRE de sélection est conservé : la 1re enceinte choisie est le coordinateur (indiqué).
 *  - Chaque ligne indique si l'enceinte quittera son groupe actuel pour rejoindre celui-ci.
 *  - Les Ports ne sont jamais proposés (l'appelant les exclut de [availableSpeakers]).
 *
 * @param availableSpeakers Enceintes proposées (Ports exclus).
 * @param existingGroup     Non-null en mode édition.
 * @param title             Titre (défaut selon le mode).
 * @param confirmLabel      Texte du bouton de validation (défaut selon le mode).
 * @param minSelected       Nombre minimal d'enceintes (2 pour un groupe, 1 pour l'entrée Aux).
 * @param showVolume        Affiche le curseur de volume du groupe.
 * @param description       Texte explicatif sous le titre (facultatif).
 * @param showCoordinatorHint Indique quelle enceinte sera coordinatrice (la 1re cochée).
 * @param onConfirm         Enceintes sélectionnées DANS L'ORDRE (la 1re = coordinateur) et volume (0–100) ou null.
 * @param onDissolve        Dissout [existingGroup] (mode édition uniquement).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupEditorSheet(
    availableSpeakers: List<Speaker>,
    existingGroup: SpeakerGroup? = null,
    sheetState: SheetState,
    onDismiss: () -> Unit,
    onConfirm: (selectedSpeakers: List<Speaker>, masterVolume: Int?) -> Unit,
    onDissolve: (() -> Unit)? = null,
    title: String = stringResource(if (existingGroup == null) R.string.cast_editor_title_create else R.string.cast_editor_title_edit),
    confirmLabel: String = stringResource(if (existingGroup == null) R.string.cast_editor_button_create else R.string.cast_editor_button_update),
    minSelected: Int = 2,
    showVolume: Boolean = true,
    description: String? = null,
    showCoordinatorHint: Boolean = true,
) {
    // Ordre de sélection conservé ; en édition : coordinateur d'abord, puis les membres
    val selectedUuids = remember {
        mutableStateListOf<String>().also { list ->
            existingGroup?.allSpeakers?.map { it.uuid }?.let { list.addAll(it) }
        }
    }
    val groupIds = remember { existingGroup?.allSpeakers?.map { it.uuid }?.toSet() ?: emptySet() }

    // Volume du groupe : moyenne des volumes des enceintes concernées au moment de l'ouverture
    val initialVolume = remember {
        val pool = existingGroup?.allSpeakers?.map { m -> availableSpeakers.firstOrNull { it.uuid == m.uuid } ?: m }
            ?: availableSpeakers
        val known = pool.map { it.volume }.filter { it in 0..100 }
        if (known.isEmpty()) 50f else known.average().toFloat()
    }
    var masterVolume by remember { mutableFloatStateOf(initialVolume) }
    var volumeTouched by remember { mutableStateOf(false) }

    FostivaBottomSheet(
        name = "Éditeur de groupe",
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(modifier = Modifier.padding(bottom = 32.dp)) {

            // ── Header ─────────────────────────────────────────────────────────
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
                )
            }
            Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
            Spacer(modifier = Modifier.height(8.dp))

            // ── Speaker selection list ─────────────────────────────────────────
            Text(
                text = stringResource(R.string.cast_editor_speakers),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )

            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                items(availableSpeakers, key = { it.uuid }) { speaker ->
                    val isSelected = speaker.uuid in selectedUuids
                    val isCoordinator = isSelected && selectedUuids.firstOrNull() == speaker.uuid
                    // Quittera son groupe actuel pour rejoindre celui-ci ?
                    val leavesGroup = isSelected && speaker.isGrouped && speaker.uuid !in groupIds
                    SpeakerToggleRow(
                        speaker = speaker,
                        isSelected = isSelected,
                        isCoordinator = isCoordinator && showCoordinatorHint,
                        leavesGroup = leavesGroup,
                        onToggle = {
                            if (isSelected) selectedUuids.remove(speaker.uuid)
                            else selectedUuids.add(speaker.uuid)
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // ── Volume du groupe ───────────────────────────────────────────────
            if (showVolume) {
                Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                Text(
                    text = stringResource(R.string.cast_editor_volume),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VolumeUp,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Slider(
                        value = masterVolume,
                        onValueChange = { masterVolume = it; volumeTouched = true },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = BrandPrimary,
                            activeTrackColor = BrandPrimary,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${masterVolume.toInt()}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Text(
                    text = stringResource(if (volumeTouched) R.string.cast_editor_volume_will_apply else R.string.cast_editor_volume_kept),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(modifier = Modifier.height(16.dp))
            }

            // ── Action buttons ─────────────────────────────────────────────────
            Column(modifier = Modifier.padding(horizontal = 24.dp)) {
                Button(
                    onClick = {
                        // Ordre de sélection conservé (la 1re enceinte = coordinateur)
                        val selected = selectedUuids.mapNotNull { id -> availableSpeakers.firstOrNull { it.uuid == id } }
                        onConfirm(selected, if (showVolume && volumeTouched) masterVolume.toInt() else null)
                        onDismiss()
                    },
                    enabled = selectedUuids.size >= minSelected,
                    colors = ButtonDefaults.buttonColors(containerColor = BrandPrimary),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(confirmLabel)
                }

                if (existingGroup != null && onDissolve != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onDissolve(); onDismiss() },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.cast_editor_dissolve))
                    }
                }
            }
        }
    }
}

// ─── Speaker toggle row ───────────────────────────────────────────────────────

@Composable
private fun SpeakerToggleRow(
    speaker: Speaker,
    isSelected: Boolean,
    isCoordinator: Boolean,
    leavesGroup: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = speaker.name,
                style = MaterialTheme.typography.bodyLarge,
            )
            val hint = when {
                isCoordinator -> stringResource(R.string.cast_editor_coordinator)
                leavesGroup   -> stringResource(R.string.cast_editor_will_leave_group)
                speaker.isPort -> stringResource(R.string.cast_port_line_output)
                else          -> null
            }
            if (hint != null) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (isSelected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = stringResource(R.string.cast_editor_selected_cd),
                tint = BrandPrimary,
            )
        }
    }
}