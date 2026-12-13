package com.fostiva.app.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.ui.audio.GroupMenuHost
import com.fostiva.app.ui.audio.GroupRequest
import com.fostiva.app.ui.audio.LocalUiLog
import com.fostiva.app.ui.audio.SelectionTopBar
import com.fostiva.app.ui.audio.SongActions
import com.fostiva.app.ui.audio.SongListItem
import com.fostiva.app.ui.audio.rememberQueueSelectionState
import com.fostiva.app.ui.audio.selectionLabel
import com.fostiva.app.ui.common.FostivaBottomSheet
import com.fostiva.app.ui.theme.BrandPrimary
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Fostiva — File de lecture (Queue Panel) v3
 *
 * v3 — MÊME COMPORTEMENT QUE L'HISTORIQUE ET LES SORTIES RÉSEAU :
 *  - Ce n'est plus un overlay maison à 85 % de hauteur : le panneau est une feuille du bas standard
 *    ([FostivaBottomSheet]). On peut donc le FERMER EN GLISSANT VERS LE BAS (ou en touchant hors du
 *    panneau, ou avec le ×), et son contenu est plafonné à 70 % de l'écran : au-delà, la liste défile
 *    DANS la feuille, et l'utilisateur voit toujours d'où il vient.
 *  - L'animation d'entrée maison (alpha + translation) est supprimée : la feuille a la sienne.
 *  - Tout est écrit dans le fichier de logs commun (catégorie UI, tag « File de lecture »).
 *
 * Conservé de la v2 :
 *  1. Drag & drop réel via detectDragGesturesAfterLongPress + offset visuel
 *     (long-press sur la poignée → drag → release → onMoveItem(from, to)).
 *  2. Bouton × pour retirer une piste (onRemoveItem(index)).
 *  3. Badge DJ IA sur les morceaux calculés par l'app (smartProposals), pas sur les ajouts manuels.
 *  4. Clé unique PAR OCCURRENCE (le même morceau peut apparaître deux fois dans la file).
 *  5. Auto-scroll vers le morceau en cours.
 *
 * AJOUT — SÉLECTION MULTIPLE (même comportement que la page Audio) : appui prolongé sur une ligne → rond de sélection, barre
 * « ✕  N pistes sélectionnées  [tout]  ⋮ » à la place du titre, menu d'actions de groupe ([GroupMenuHost]) avec en plus
 * « Retirer de la file ». La sélection se fait par OCCURRENCE (le même morceau peut figurer deux fois dans la file).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueuePanel(
    queue          : List<Song>,
    smartProposals : List<Song>,
    currentIndex   : Int,
    isSmartShuffle : Boolean,
    onDismiss      : () -> Unit,
    onPlayAt       : (Int) -> Unit,
    onMoveItem     : (from: Int, to: Int) -> Unit,
    onRemoveItem   : (index: Int) -> Unit,
    // AJOUT (sélection multiple) : actions de groupe, favoris, et retrait de plusieurs lignes d'un coup (positions dans la file).
    actions        : SongActions,
    favouriteIds   : Set<Long>,
    onRemoveItems  : (indices: List<Int>) -> Unit,
) {
    val density    = LocalDensity.current
    val log        = LocalUiLog.current
    val listState  = rememberLazyListState()
    val scope      = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(Unit) {
        log("File de lecture", "ouverture — ${queue.size} morceau(x), en cours = index $currentIndex, DJ IA = $isSmartShuffle")
    }

    // v5 : clé unique PAR OCCURRENCE (la file peut contenir deux fois le même morceau) — aussi utilisée par la sélection.
    val itemKeys = remember(queue) {
        val seen = HashMap<Long, Int>()
        queue.map { s -> val n = (seen[s.id] ?: 0); seen[s.id] = n + 1; "q_${s.id}_$n" }
    }

    // ── Sélection multiple ──────────────────────────────────────────────
    val selection = rememberQueueSelectionState("File de lecture")
    val resources = LocalContext.current.resources
    var groupRequest by remember { mutableStateOf<GroupRequest?>(null) }
    // Positions (dans la file) des lignes cochées au moment où le menu de groupe s'ouvre : utilisées par « Retirer de la file ».
    var groupIndices by remember { mutableStateOf<List<Int>>(emptyList()) }
    // La file a changé (retrait, ajout par le DJ…) : on oublie les lignes cochées qui n'existent plus.
    LaunchedEffect(itemKeys) { selection.retainOnly(itemKeys.toSet()) }

    fun openSelectionActions() {
        val indices = queue.indices.filter { selection.isSelected(itemKeys[it]) }
        log("File de lecture", "menu d'actions sur la sélection (${indices.size}) — positions ${indices.take(20)}")
        groupIndices = indices
        groupRequest = GroupRequest(
            title = selectionLabel(resources, indices.size),
            songs = indices.map { queue[it] },
            onActionDone = { selection.clear("action effectuée") },
        )
    }

    // Fermeture par le bouton × : on laisse la feuille se replier AVANT de retirer le composable.
    fun closeAnimated(how: String) {
        log("File de lecture", "fermeture ($how)")
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }

    // ── État drag ──────────────────────────────────────────────────────
    var dragFromIndex  by remember { mutableIntStateOf(-1) }
    var dragToIndex    by remember { mutableIntStateOf(-1) }
    var dragOffsetY    by remember { mutableFloatStateOf(0f) }
    var itemHeightPx   by remember { mutableFloatStateOf(72f * density.density) } // hauteur estimée

    FostivaBottomSheet(
        name             = "File de lecture",
        onDismissRequest = onDismiss,   // le log « fermé par geste » est écrit par FostivaBottomSheet
        sheetState       = sheetState,
    ) {
        // ── En-tête (remplacé par la barre de sélection pendant une sélection) ──
        if (selection.isActive) {
            SelectionTopBar(
                count = selection.count,
                onClear = { reason -> selection.clear(reason) },
                onOpenActions = { openSelectionActions() },
                onSelectAll = if (selection.count < queue.size) {
                    { selection.selectAll(itemKeys) }
                } else null,
            )
        } else Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, bottom = 8.dp),
        ) {
            Text(
                text     = stringResource(R.string.queue_title),
                style    = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            if (isSmartShuffle) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(BrandPrimary.copy(alpha = 0.12f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector        = Icons.Rounded.SmartDisplay,
                        contentDescription = null,
                        tint               = BrandPrimary,
                        modifier           = Modifier.size(14.dp),
                    )
                    Text(
                        text  = " " + stringResource(R.string.queue_dj_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = BrandPrimary,
                    )
                }
            }
            IconButton(onClick = { closeAnimated("bouton ×") }) {
                Icon(
                    imageVector        = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.queue_close_cd),
                    tint               = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

        // ── Liste ──────────────────────────────────────────────
        // weight(fill = false) : la liste occupe la place restante sous l'en-tête, jusqu'au plafond de la feuille.
        LazyColumn(
            state    = listState,
            modifier = Modifier.weight(1f, fill = false),
        ) {
            itemsIndexed(queue, key = { i, _ -> itemKeys.getOrElse(i) { "q_i$i" } }) { index, song ->
                val isNowPlaying = index == currentIndex
                val isDragging   = dragFromIndex == index

                val bgColor by animateColorAsState(
                    when {
                        isDragging   -> MaterialTheme.colorScheme.surfaceVariant
                        isNowPlaying -> BrandPrimary.copy(alpha = 0.08f)
                        else         -> Color.Transparent
                    },
                    animationSpec = tween(200),
                    label         = "queue_bg_$index",
                )

                Box(
                    modifier = Modifier
                        .background(bgColor)
                        .onGloballyPositioned { coords ->
                            // Mémorise la hauteur réelle du premier item
                            if (index == 0) itemHeightPx = coords.size.height.toFloat()
                        }
                        // Décalage visuel pendant le drag
                        .then(
                            if (isDragging) Modifier
                                .offset { IntOffset(0, dragOffsetY.roundToInt()) }
                                .shadow(8.dp)
                            else Modifier
                        ),
                ) {
                    SongListItem(
                        song        = song,
                        isPlaying   = isNowPlaying,
                        showArtwork = true,
                        onClick     = {
                            if (selection.isActive) {
                                selection.toggle(itemKeys[index], song)
                            } else {
                                log("File de lecture", "lecture index $index '${song.title}'(${song.id})")
                                onPlayAt(index); onDismiss()
                            }
                        },
                        onMoreClick = {},
                        onLongClick = { selection.toggle(itemKeys[index], song) },
                        selectionMode = selection.isActive,
                        selected      = selection.isSelected(itemKeys[index]),
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Badge DJ IA pour les pistes futures calculées par l'IA
                                // v5 : seulement pour les morceaux AUTO (smartProposals = le suivant calculé par l'app) ;
                                // les morceaux ajoutés à la main n'ont pas ce badge.
                                if (isSmartShuffle && index > currentIndex && smartProposals.any { it.id == song.id }) {
                                    Icon(
                                        imageVector        = Icons.Rounded.SmartDisplay,
                                        contentDescription = stringResource(R.string.queue_suggested_by_ai_dj),
                                        tint               = BrandPrimary.copy(alpha = 0.5f),
                                        modifier           = Modifier
                                            .padding(end = 4.dp)
                                            .size(14.dp),
                                    )
                                }
                                // ── Bouton × (supprimer) ──────────────────
                                IconButton(
                                    onClick  = {
                                        log("File de lecture", "retrait index $index '${song.title}'(${song.id})")
                                        onRemoveItem(index)
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector        = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.queue_remove_cd),
                                        tint               = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                        modifier           = Modifier.size(18.dp),
                                    )
                                }

                                // ── Poignée drag (long-press) ─────────────
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .pointerInput(index) {
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = { _ ->
                                                    dragFromIndex = index
                                                    dragToIndex   = index
                                                    dragOffsetY   = 0f
                                                },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    dragOffsetY += dragAmount.y

                                                    // Calcule l'index cible
                                                    val newTo = (dragFromIndex + (dragOffsetY / itemHeightPx).roundToInt())
                                                        .coerceIn(0, queue.size - 1)
                                                    if (newTo != dragToIndex) {
                                                        dragToIndex = newTo
                                                        // Scroll automatique si près des bords
                                                        scope.launch {
                                                            if (newTo <= listState.firstVisibleItemIndex + 1)
                                                                listState.animateScrollToItem((newTo - 1).coerceAtLeast(0))
                                                            else if (newTo >= listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0)
                                                                listState.animateScrollToItem(newTo)
                                                        }
                                                    }
                                                },
                                                onDragEnd = {
                                                    val from = dragFromIndex
                                                    val to   = dragToIndex
                                                    if (from >= 0 && from != to) {
                                                        log("File de lecture", "déplacement $from → $to '${song.title}'(${song.id})")
                                                        onMoveItem(from, to)
                                                    } else {
                                                        log("File de lecture", "glisser-déposer terminé sans déplacement (index $from)")
                                                    }
                                                    dragFromIndex = -1
                                                    dragToIndex   = -1
                                                    dragOffsetY   = 0f
                                                },
                                                onDragCancel = {
                                                    dragFromIndex = -1
                                                    dragToIndex   = -1
                                                    dragOffsetY   = 0f
                                                },
                                            )
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector        = Icons.Rounded.DragHandle,
                                        contentDescription = stringResource(R.string.queue_drag_cd),
                                        tint               = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                    )
                }
            }

            // Les pistes DJ sont directement dans la queue (plus de section séparée).
            item { Spacer(modifier = Modifier.height(32.dp)) }
        }
    }

    // ── Menu d'actions de groupe (sélection) : « Retirer de la file » à la place de « Ajouter à la file » ──
    GroupMenuHost(
        request           = groupRequest,
        actions           = actions,
        favouriteIds      = favouriteIds,
        onClose           = { groupRequest = null },
        onRemoveFromQueue = { _ ->
            log("File de lecture", "retrait de la sélection : ${groupIndices.size} ligne(s), positions $groupIndices")
            onRemoveItems(groupIndices)
        },
    )

    // Auto-scroll vers la piste courante à l'ouverture et à chaque changement de morceau
    LaunchedEffect(currentIndex) {
        if (currentIndex >= 0 && queue.isNotEmpty()) {
            listState.animateScrollToItem(currentIndex)
        }
    }
}