package com.fostiva.app.ui.cast

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SettingsInputComponent
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.data.model.SpeakerGroup
import com.fostiva.app.data.model.SpeakerProtocol
import com.fostiva.app.ui.common.FostivaBottomSheet
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.viewmodel.CastViewModel

/**
 * Fostiva — CastPanel v7
 *
 * v7 — HAUTEUR : la feuille passe par [FostivaBottomSheet] (contenu plafonné à 70 % de l'écran, la liste
 * défile ensuite) pour que l'utilisateur garde un repère de l'écran d'où il vient.
 *
 * Fostiva — CastPanel v6
 *
 * v6 — LE PORT EST AUSSI UNE SORTIE
 *  - Le Port apparaît dans « Enceintes Wi-Fi » (mention « Port · sortie ligne ») : on peut le choisir
 *    comme sortie du téléphone et le mettre dans un groupe. La section « Ports Sonos · Entrée Aux »
 *    reste, pour diffuser SON entrée.
 *  - Entrée Aux : on coche les enceintes qui joueront avec le Port (aucune = le Port seul). Le Port
 *    devient coordinateur du groupe (c'est la seule façon dont Sonos accepte de jouer son entrée).
 *
 * Fostiva — CastPanel v5
 *
 * v5 — GROUPES, VOLUMES PAR PIÈCE, PORTS, ENTRÉE AUX
 *  - CARTE DE GROUPE : curseur de volume du GROUPE + liste dépliable des enceintes avec chacune son
 *    propre curseur (rééquilibrer les pièces) ; boutons Modifier (composition, volume, dissolution).
 *  - PORTS SONOS : section dédiée « Ports Sonos ». Un Port n'est pas une enceinte : il n'apparaît
 *    pas dans « Enceintes Wi-Fi », ne peut pas être choisi comme sortie du téléphone ni mis dans un
 *    groupe. Toucher un Port ouvre le choix des enceintes qui joueront son ENTRÉE AUX (elles sont
 *    groupées automatiquement si plusieurs).
 *  - Bandeau d'erreur : les échecs (groupe, volume, entrée Aux, diffusion) sont enfin affichés.
 *  - Groupe actif repéré par l'UUID du coordinateur (l'ID de groupe Sonos change à chaque modification).
 *
 * v4 (rappel) : bouton « Téléphone » en tête pour arrêter le cast ; volume du groupe = masterVolume ;
 * carte enceinte intégrée.
 */

/** Ce que la feuille d'édition est en train de faire. */
private sealed interface EditorTarget {
    object Create : EditorTarget
    class Edit(val group: SpeakerGroup) : EditorTarget
    class LineIn(val port: Speaker) : EditorTarget
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastPanel(
    sheetState: SheetState,
    onDismiss : () -> Unit,
    modifier  : Modifier = Modifier,
    viewModel : CastViewModel = hiltViewModel(),
) {
    val speakers        by viewModel.speakers.collectAsState()
    val groups          by viewModel.groups.collectAsState()
    val activeSpeakerId by viewModel.activeSpeakerId.collectAsState()
    val activeGroupId   by viewModel.activeGroupId.collectAsState()
    val lineInPortId    by viewModel.lineInPortId.collectAsState()
    val isDiscovering   by viewModel.isDiscovering.collectAsState()
    val wifiError       by viewModel.wifiError.collectAsState()
    val groupBusy       by viewModel.groupBusy.collectAsState()
    val isCasting       by viewModel.isCasting.collectAsState()
    val error           by viewModel.error.collectAsState()

    // v6 : le Port est AUSSI une sortie (liste complète) ; la section « Ports » sert à son entrée Aux
    val outputs = speakers
    val ports   = remember(speakers) { speakers.filter { it.isPort } }
    // Enceintes proposées pour l'entrée Aux : tout sauf les Ports (le Port source est implicitement coordinateur)
    val lineInTargets = remember(speakers) { speakers.filter { !it.isPort } }

    // IDs des enceintes faisant partie d'un groupe
    val speakerIdsInGroups = remember(groups) {
        groups.flatMap { it.allSpeakers.map { s -> s.id } }.toSet()
    }

    var editor by remember { mutableStateOf<EditorTarget?>(null) }
    var expandedGroupId by remember { mutableStateOf<String?>(null) }
    val editorSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    FostivaBottomSheet(
        name             = "Sorties réseau",
        onDismissRequest = onDismiss,
        sheetState       = sheetState,
        modifier         = modifier,
    ) {
        LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {

            // ── Header ────────────────────────────────────────────────
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Text(
                        text     = stringResource(R.string.cast_audio_output),
                        style    = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (isDiscovering) {
                        CircularProgressIndicator(
                            modifier    = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    IconButton(onClick = viewModel::refreshSpeakers) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.cast_refresh),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Spacer(Modifier.height(4.dp))
            }

            // ── Bandeau d'erreur ──────────────────────────────────────
            if (error != null) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f))
                            .padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                    ) {
                        Text(
                            text     = error?.asString() ?: "",
                            style    = MaterialTheme.typography.bodySmall,
                            color    = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = viewModel::clearError) { Text("OK") }
                    }
                }
            }

            // ── BOUTON TÉLÉPHONE (arrêt du cast) ──────────────────────
            item {
                PhoneOutputCard(
                    isActive = !isCasting && activeSpeakerId == null && activeGroupId == null && lineInPortId == null,
                    onClick  = { viewModel.deselectOutput() },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            // ── Section enceintes ─────────────────────────────────────
            item { SectionLabel(stringResource(R.string.cast_wifi_speakers)) }

            if (isDiscovering && speakers.isEmpty()) {
                item { DiscoveryPlaceholder(stringResource(R.string.cast_searching)) }
            } else if (!isDiscovering && speakers.isEmpty()) {
                item {
                    Text(
                        text = wifiError?.asString()
                            ?: stringResource(R.string.cast_no_speaker_found),
                        style    = MaterialTheme.typography.bodySmall,
                        color    = if (wifiError != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    )
                }
            } else {
                items(outputs, key = { it.id }) { speaker ->
                    CastSpeakerCard(
                        speaker        = speaker,
                        isActive       = speaker.id == activeSpeakerId,
                        isInGroup      = speaker.id in speakerIdsInGroups,
                        onSelect       = { viewModel.selectSpeaker(speaker) },
                        onVolumeChange = { v -> viewModel.setSpeakerVolume(speaker, v) },
                        modifier       = Modifier.padding(horizontal = 16.dp, vertical = 3.dp),
                    )
                }
            }

            // ── Section groupes ───────────────────────────────────────
            if (groups.isNotEmpty()) {
                item { SectionLabel(stringResource(R.string.cast_sonos_groups)) }
                items(groups, key = { it.groupId ?: it.coordinator.id }) { group ->
                    // Volumes À JOUR des membres (les copies du groupe peuvent être périmées)
                    val liveMembers = group.allSpeakers.map { m -> speakers.firstOrNull { it.id == m.id } ?: m }
                    val gid = group.coordinator.id
                    CastGroupCard(
                        group          = group,
                        liveMembers    = liveMembers,
                        isActive       = gid == activeGroupId,
                        expanded       = expandedGroupId == gid,
                        onToggleExpand = { expandedGroupId = if (expandedGroupId == gid) null else gid },
                        onSelect       = { viewModel.selectGroup(group) },
                        onGroupVolume  = { v -> viewModel.setGroupMasterVolume(group, v) },
                        onMemberVolume = { m, v -> viewModel.setSpeakerVolume(m, v) },
                        onEdit         = { editor = EditorTarget.Edit(group) },
                        modifier       = Modifier.padding(horizontal = 16.dp, vertical = 3.dp),
                    )
                }
            }

            // ── Section ports (entrée Aux) ────────────────────────────
            if (ports.isNotEmpty()) {
                item { SectionLabel(stringResource(R.string.cast_sonos_ports_line_in)) }
                items(ports, key = { "port-" + it.id }) { port ->
                    PortCard(
                        port     = port,
                        isActive = port.id == lineInPortId,
                        enabled  = groupBusy == null,
                        onClick  = { editor = EditorTarget.LineIn(port) },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp),
                    )
                }
            }

            // ── Créer groupe ──────────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                if (groupBusy != null) {
                    DiscoveryPlaceholder(groupBusy?.asString() ?: "")
                } else {
                    FilledTonalButton(
                        onClick  = { editor = EditorTarget.Create },
                        enabled  = outputs.size >= 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.cast_create_group), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }

    // ── Feuille d'édition (création / modification / choix des enceintes de l'entrée Aux) ──
    val target = editor
    if (target != null) {
        when (target) {
            is EditorTarget.Create -> GroupEditorSheet(
                availableSpeakers = outputs,
                sheetState        = editorSheetState,
                onDismiss         = { editor = null },
                onConfirm         = { selected, volume -> viewModel.createGroup(selected, volume) },
            )
            is EditorTarget.Edit -> GroupEditorSheet(
                availableSpeakers = outputs,
                existingGroup     = target.group,
                sheetState        = editorSheetState,
                onDismiss         = { editor = null },
                onConfirm         = { selected, volume -> viewModel.updateGroup(target.group, selected, volume) },
                onDissolve        = { viewModel.dissolveGroup(target.group) },
            )
            is EditorTarget.LineIn -> GroupEditorSheet(
                availableSpeakers   = lineInTargets,
                sheetState          = editorSheetState,
                onDismiss           = { editor = null },
                onConfirm           = { selected, _ -> viewModel.playLineIn(target.port, selected) },
                title               = stringResource(R.string.cast_line_in_title, target.port.name),
                description         = stringResource(R.string.cast_line_in_explanation, target.port.name),
                confirmLabel        = stringResource(R.string.cast_line_in_play),
                minSelected         = 0,
                showVolume          = false,
                showCoordinatorHint = false,
            )
        }
    }
}

// ── Composants internes ───────────────────────────────────────────────────────

/**
 * Carte "Téléphone" — sortie locale, toujours en tête de liste.
 * Appuyer dessus arrête le cast et revient au haut-parleur du téléphone.
 */
@Composable
private fun PhoneOutputCard(
    isActive : Boolean,
    onClick  : () -> Unit,
    modifier : Modifier = Modifier,
) {
    val bg     = if (isActive) BrandPrimary.copy(alpha = 0.10f)
    else MaterialTheme.colorScheme.surfaceVariant
    val accent = if (isActive) BrandPrimary else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        IconBadge(Icons.Rounded.PhoneAndroid, accent, stringResource(R.string.cast_phone))
        Spacer(Modifier.width(14.dp))
        Column {
            Text(
                text  = stringResource(R.string.cast_phone),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text  = stringResource(if (isActive) R.string.cast_active_output else R.string.cast_local_playback),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (isActive) {
            Spacer(Modifier.weight(1f))
            ActiveDot()
        }
    }
}

/**
 * Carte enceinte (hors groupe) avec slider volume.
 */
@Composable
private fun CastSpeakerCard(
    speaker       : Speaker,
    isActive      : Boolean,
    isInGroup     : Boolean,
    onSelect      : () -> Unit,
    onVolumeChange: (Int) -> Unit,
    modifier      : Modifier = Modifier,
) {
    val bg     = if (isActive) BrandPrimary.copy(alpha = 0.10f)
    else MaterialTheme.colorScheme.surfaceVariant
    val accent = if (isActive) BrandPrimary else MaterialTheme.colorScheme.primary

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(onClick = onSelect)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(
                if (speaker.protocol == SpeakerProtocol.SONOS) Icons.Rounded.SurroundSound else Icons.Rounded.Speaker,
                accent, null,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(speaker.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    text  = when {
                        isInGroup      -> stringResource(R.string.cast_in_group_hint)
                        speaker.isPort -> stringResource(R.string.cast_port_line_output)
                        else           -> speaker.protocol.name.replaceFirstChar { it.uppercase() }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isActive) ActiveDot()
        }
        VolumeRow(
            volume   = speaker.volume,
            accent   = accent,
            onCommit = onVolumeChange,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/**
 * Carte de GROUPE : volume du groupe, liste dépliable des enceintes (chacune son volume),
 * bouton Modifier. Toucher la carte sélectionne le groupe comme sortie.
 */
@Composable
private fun CastGroupCard(
    group         : SpeakerGroup,
    liveMembers   : List<Speaker>,
    isActive      : Boolean,
    expanded      : Boolean,
    onToggleExpand: () -> Unit,
    onSelect      : () -> Unit,
    onGroupVolume : (Int) -> Unit,
    onMemberVolume: (Speaker, Int) -> Unit,
    onEdit        : () -> Unit,
    modifier      : Modifier = Modifier,
) {
    val bg     = if (isActive) BrandPrimary.copy(alpha = 0.10f)
    else MaterialTheme.colorScheme.surfaceVariant
    val accent = if (isActive) BrandPrimary else MaterialTheme.colorScheme.primary

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(onClick = onSelect)
            .padding(start = 14.dp, top = 10.dp, bottom = 14.dp, end = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Rounded.SurroundSound, accent, null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(group.displayName, style = MaterialTheme.typography.titleSmall)
                Text(
                    text  = stringResource(R.string.cast_group_title, group.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isActive) ActiveDot()
            IconButton(onClick = onToggleExpand) {
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = stringResource(if (expanded) R.string.cast_group_hide_speakers else R.string.cast_group_adjust_speakers),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = stringResource(R.string.cast_group_edit),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Volume du GROUPE
        Text(
            text     = stringResource(R.string.cast_group_volume),
            style    = MaterialTheme.typography.labelSmall,
            color    = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        VolumeRow(
            volume   = (group.masterVolume * 100).toInt().coerceIn(0, 100),
            accent   = accent,
            onCommit = onGroupVolume,
            modifier = Modifier.padding(end = 8.dp),
        )

        // Volume de chaque enceinte (rééquilibrage des pièces)
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            Divider(
                color    = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                modifier = Modifier.padding(end = 8.dp),
            )
            liveMembers.forEach { member ->
                Text(
                    text     = member.name + if (member.id == group.coordinator.id) stringResource(R.string.cast_coordinator_suffix) else "",
                    style    = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
                VolumeRow(
                    volume   = member.volume,
                    accent   = accent,
                    onCommit = { v -> onMemberVolume(member, v) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }
    }
}

/**
 * Carte d'un PORT Sonos (source avec entrée Aux) : toucher ouvre le choix des enceintes
 * qui joueront son entrée Aux.
 */
@Composable
private fun PortCard(
    port    : Speaker,
    isActive: Boolean,
    enabled : Boolean,
    onClick : () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg     = if (isActive) BrandPrimary.copy(alpha = 0.10f)
    else MaterialTheme.colorScheme.surfaceVariant
    val accent = if (isActive) BrandPrimary else MaterialTheme.colorScheme.primary

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp),
    ) {
        IconBadge(Icons.Rounded.SettingsInputComponent, accent, "Port")
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(port.name, style = MaterialTheme.typography.titleSmall)
            Text(
                text  = when {
                    isActive -> stringResource(R.string.cast_line_in_playing)
                    enabled  -> stringResource(R.string.cast_line_in_source_tap)
                    else     -> stringResource(R.string.cast_line_in_source)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (isActive) ActiveDot()
    }
}

// ── Briques communes ──────────────────────────────────────────────────────────

/** Curseur de volume 0–100 ; [volume] < 0 = inconnu (curseur désactivé). Valide au relâchement. */
@Composable
private fun VolumeRow(
    volume  : Int,
    accent  : Color,
    onCommit: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val unknown = volume < 0
    var value by remember(volume) { mutableFloatStateOf(volume.coerceAtLeast(0).toFloat()) }

    Row(
        verticalAlignment     = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier              = modifier,
    ) {
        Icon(
            Icons.Rounded.VolumeUp, null,
            modifier = Modifier.size(16.dp),
            tint     = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value                 = value,
            onValueChange         = { value = it },
            enabled               = !unknown,
            onValueChangeFinished = { if (!unknown) onCommit(value.toInt()) },
            valueRange            = 0f..100f,
            colors                = SliderDefaults.colors(
                thumbColor       = accent,
                activeTrackColor = accent,
            ),
            modifier = Modifier.weight(1f),
        )
        Text(
            text     = if (unknown) "…" else "${value.toInt()}",
            style    = MaterialTheme.typography.labelSmall,
            color    = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(28.dp),
        )
    }
}

@Composable
private fun IconBadge(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color, description: String?) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Icon(
            imageVector        = icon,
            contentDescription = description,
            tint               = tint,
            modifier           = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun ActiveDot() {
    Box(Modifier.size(8.dp).clip(CircleShape).background(BrandPrimary))
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text     = text.uppercase(),
        style    = MaterialTheme.typography.labelSmall,
        color    = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
    )
}

@Composable
private fun DiscoveryPlaceholder(label: String) {
    Box(
        contentAlignment = Alignment.Center,
        modifier         = Modifier.fillMaxWidth().padding(vertical = 20.dp),
    ) {
        Column(
            horizontalAlignment  = Alignment.CenterHorizontally,
            verticalArrangement  = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
            Text(label, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}