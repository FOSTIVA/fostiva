package com.fostiva.app.ui.audio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.ui.theme.BrandPrimary

/**
 * Fostiva — Sélection multiple (page Audio) : état + barre du haut + pastille.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — appui prolongé sur une chanson = sélection multiple
 * ════════════════════════════════════════════════════════════════════
 * Tout ce qui est "sélection" est regroupé ici pour être RÉUTILISÉ par les
 * quatre sous-onglets, le détail artiste/album et l'historique :
 *  - [SelectionState]   : liste ordonnée des chansons cochées (ordre des appuis).
 *  - [SelectionTopBar]  : barre "✕  N pistes sélectionnées  [tout sélectionner]  ⋮" (même forme/couleur
 *                         que la SearchBar qu'elle remplace).
 *  - [SelectionCircle]  : rond plein + check (coché) ou rond vide (non coché).
 *  - [QueueSelectionState] : variante pour la FILE DE LECTURE, où le même morceau peut figurer deux fois (la sélection
 *                         s'y fait donc par OCCURRENCE, pas par identifiant de chanson).
 *  - [LocalUiLog]       : journalisation UI vers le fichier de logs commun.
 */

/**
 * Journal UI → PlayerUiLog (catégorie UI de DjLogger, donc MÊME fichier de session
 * que le reste de l'app). Fourni UNE SEULE fois, à la racine de FostivaApp, pour ne
 * pas faire descendre un logger dans chaque composable. Par défaut : no-op (previews).
 */
val LocalUiLog = staticCompositionLocalOf<(tag: String, message: String) -> Unit> { { _, _ -> } }

@Stable
class SelectionState internal constructor(
    private val log: (String) -> Unit,
) {
    /** Chansons cochées, dans l'ordre où l'utilisateur les a cochées. */
    var songs: List<Song> by mutableStateOf(emptyList())
        private set

    private var ids: Set<Long> by mutableStateOf(emptySet())

    val isActive: Boolean get() = songs.isNotEmpty()
    val count: Int get() = songs.size

    fun isSelected(songId: Long): Boolean = songId in ids

    /** Coche/décoche [song]. Le mode sélection s'active au 1er coché et s'arrête au dernier décoché. */
    fun toggle(song: Song) {
        val wasActive = isActive
        if (isSelected(song.id)) {
            songs = songs.filterNot { it.id == song.id }
            ids = ids - song.id
            log("retrait ${tag(song)} → $count sélectionnée(s)")
            if (!isActive) log("fin de sélection (dernière chanson décochée)")
        } else {
            songs = songs + song
            ids = ids + song.id
            log(
                if (!wasActive) "DÉBUT de sélection (appui prolongé) avec ${tag(song)}"
                else "ajout ${tag(song)} → $count sélectionnée(s)",
            )
        }
    }

    /**
     * Coche TOUTES les chansons de [all] (bouton « tout sélectionner » de l'onglet Titres : c'est ainsi
     * qu'on partage / ajoute toute la bibliothèque, ou tous les résultats d'une recherche).
     */
    fun selectAll(all: List<Song>) {
        if (all.isEmpty()) return
        val seen = HashSet<Long>()
        val distinct = all.filter { seen.add(it.id) }
        log("TOUT sélectionner : ${distinct.size} chanson(s) (il y en avait ${songs.size} de cochées)")
        songs = distinct
        ids = seen
    }

    fun clear(reason: String) {
        if (!isActive) return
        log("fin de sélection — $reason ($count chanson(s) étaient sélectionnées)")
        songs = emptyList()
        ids = emptySet()
    }

    private fun tag(s: Song) = "'${s.displayTitle.take(40)}' (id=${s.id})"
}

/**
 * Sélection multiple de la FILE DE LECTURE. Clé = identifiant d'OCCURRENCE (« q_<id>_<n> », voir QueuePanel) et non l'identifiant
 * de la chanson : cocher la 2e occurrence d'un morceau ne coche pas la 1re, et « Retirer de la file » retire la bonne ligne.
 */
@Stable
class QueueSelectionState internal constructor(
    private val log: (String) -> Unit,
) {
    private var selectedKeys: Set<String> by mutableStateOf(emptySet())

    val isActive: Boolean get() = selectedKeys.isNotEmpty()
    val count: Int get() = selectedKeys.size

    fun isSelected(key: String): Boolean = key in selectedKeys

    /** Coche/décoche l'occurrence [key] (de [song]). Le mode sélection s'active au 1er coché et s'arrête au dernier décoché. */
    fun toggle(key: String, song: Song) {
        val wasActive = isActive
        if (isSelected(key)) {
            selectedKeys = selectedKeys - key
            log("retrait '${song.displayTitle.take(40)}' (id=${song.id}, occurrence $key) → $count sélectionnée(s)")
            if (!isActive) log("fin de sélection (dernière ligne décochée)")
        } else {
            selectedKeys = selectedKeys + key
            log(
                if (!wasActive) "DÉBUT de sélection (appui prolongé) avec '${song.displayTitle.take(40)}' (id=${song.id}, occurrence $key)"
                else "ajout '${song.displayTitle.take(40)}' (id=${song.id}, occurrence $key) → $count sélectionnée(s)",
            )
        }
    }

    /** Coche toute la file ([keys] = clés de toutes les occurrences). */
    fun selectAll(keys: List<String>) {
        if (keys.isEmpty()) return
        log("TOUT sélectionner : ${keys.size} ligne(s) de la file (il y en avait $count de cochées)")
        selectedKeys = keys.toSet()
    }

    /** Après un changement de la file (retrait, ajout…) : oublie les clés qui n'existent plus. */
    fun retainOnly(valid: Set<String>) {
        val kept = selectedKeys.filter { it in valid }.toSet()
        if (kept.size == selectedKeys.size) return
        log("la file a changé : ${selectedKeys.size - kept.size} ligne(s) cochée(s) n'existent plus → ${kept.size} restante(s)")
        selectedKeys = kept
    }

    fun clear(reason: String) {
        if (!isActive) return
        log("fin de sélection — $reason ($count ligne(s) étaient sélectionnées)")
        selectedKeys = emptySet()
    }
}

@Composable
fun rememberQueueSelectionState(scope: String): QueueSelectionState {
    val uiLog = LocalUiLog.current
    return remember(scope) { QueueSelectionState { msg -> uiLog("Sélection/$scope", msg) } }
}

/** [scope] = nom de l'écran (Pistes, Genres, Artiste…), uniquement pour repérer l'origine dans les logs. */
@Composable
fun rememberSelectionState(scope: String): SelectionState {
    val uiLog = LocalUiLog.current
    return remember(scope) { SelectionState { msg -> uiLog("Sélection/$scope", msg) } }
}

/** "1 piste sélectionnée" / "N pistes sélectionnées". */
/** Libellé « N pistes sélectionnées » SANS Compose : appelable depuis un clic. [resources] vient de `LocalContext.current.resources`. */
fun selectionLabel(resources: android.content.res.Resources, count: Int): String =
    resources.getQuantityString(R.plurals.count_selected_tracks, count, count)

/**
 * Barre affichée à la place de la SearchBar pendant une sélection.
 * ✕ annule la sélection ; ⋮ ouvre le menu d'actions de groupe (voir [GroupMenuHost]).
 * Le bouton retour système annule aussi la sélection (sans quitter l'écran).
 *
 * [onSelectAll] : non nul = affiche le bouton « tout sélectionner » (onglet Titres uniquement, tant que
 * tout n'est pas déjà coché). Le fournisseur décide de la liste concernée.
 */
@Composable
fun SelectionTopBar(
    state: SelectionState,
    onOpenActions: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectAll: (() -> Unit)? = null,
) {
    SelectionTopBar(
        count = state.count,
        onClear = { reason -> state.clear(reason) },
        onOpenActions = onOpenActions,
        modifier = modifier,
        onSelectAll = onSelectAll,
    )
}

/**
 * Même barre, indépendante du type d'état (chansons, occurrences de la file de lecture…) : [count] lignes cochées,
 * [onClear] reçoit la raison (pour le journal) quand l'utilisateur annule.
 */
@Composable
fun SelectionTopBar(
    count: Int,
    onClear: (reason: String) -> Unit,
    onOpenActions: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectAll: (() -> Unit)? = null,
) {
    BackHandler(enabled = count > 0) { onClear("bouton retour") }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(28.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 4.dp),
        ) {
            IconButton(onClick = { onClear("croix de la barre de sélection") }) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.selection_cancel_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = quantityString(R.plurals.count_selected_tracks, count, count),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (onSelectAll != null) {
                IconButton(onClick = onSelectAll) {
                    Icon(
                        imageVector = Icons.Rounded.SelectAll,
                        contentDescription = stringResource(R.string.selection_select_all_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onOpenActions) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.selection_actions_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Rond plein (accent Fostiva) + check si [selected], rond vide sinon. */
@Composable
fun SelectionCircle(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .then(
                if (selected) Modifier.background(BrandPrimary)
                else Modifier.border(2.dp, MaterialTheme.colorScheme.outline, CircleShape),
            ),
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = stringResource(R.string.selection_selected_cd),
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}