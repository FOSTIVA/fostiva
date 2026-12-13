package com.fostiva.app.ui.audio

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import com.fostiva.app.R
import com.fostiva.app.util.AudioSort
import com.fostiva.app.util.AudioSortKey
import com.fostiva.app.util.AudioTab

/**
 * Fostiva — Panneau « Trier » de la page Audio.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER (voir discussion — bouton de tri à gauche de l'historique)
 * ════════════════════════════════════════════════════════════════════
 * Utilisé par la page Audio (une fois par sous-page) ET par l'écran d'une playlist ([AudioTab.PLAYLIST],
 * avec en plus le critère « Ordre de la playlist »).
 * Même bottom sheet que le ⋮ d'une piste ([ContextMenuSheet] / [ContextMenuItem], donc mêmes
 * couleurs, même style). Deux groupes de lignes :
 *  - « critère » : alphabétique (nom du fichier / artiste / album / genre selon la sous-page),
 *    récence (date de modification du fichier, éditions de métadonnées Fostiva comprises) et durée
 *    (totale pour artistes / albums / genres) ;
 *  - « ordre » : croissant ou décroissant.
 * Chaque choix s'applique tout de suite (la liste derrière se met à jour) et le panneau reste ouvert
 * pour pouvoir régler critère ET ordre ; on le ferme en glissant ou en touchant à côté.
 * Le critère secondaire est toujours alphabétique — non réglable, donc absent du panneau.
 * NOUVEAU : critères supplémentaires issus des métadonnées (titre, artiste, album, année, date d'ajout, taille, qualité,
 * nombre de pistes) — chaque sous-page n'en propose que ceux qui ont un sens pour elle (voir [keysFor]) ; les valeurs inconnues
 * restent en fin de liste. Le panneau défile si la liste dépasse l'écran.
 *
 * @param tab    Sous-page concernée (voir [AudioTab]) : change les libellés.
 * @param sort   Tri actuel de cette sous-page.
 * @param onSortChange Appelé à chaque changement (critère ou ordre).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioSortSheet(
    tab: Int,
    sort: AudioSort,
    onSortChange: (AudioSort) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val log = LocalUiLog.current
    val tabLabel = if (tab == AudioTab.PLAYLIST) "Playlist" else AudioTab.LABELS.getOrElse(tab) { "" }

    LaunchedEffect(Unit) { log("Tri", "ouverture du panneau de tri — sous-page $tabLabel (actuel : ${summary(tab, sort)})") }

    fun pick(newSort: AudioSort, what: String) {
        log("Tri", "choix « $what » — sous-page $tabLabel : ${summary(tab, sort)} → ${summary(tab, newSort)}")
        onSortChange(newSort)
    }

    ContextMenuSheet(
        title = stringResource(
            R.string.sort_title_for_tab,
            stringResource(if (tab == AudioTab.PLAYLIST) R.string.sort_tab_playlist else AudioTab.LABEL_RES.getOrElse(tab) { R.string.sort_title }),
        ),
        subtitle = summaryText(tab, sort),
        sheetState = sheetState,
        onDismiss = {
            log("Tri", "fermeture du panneau de tri — sous-page $tabLabel (final : ${summary(tab, sort)})")
            onDismiss()
        },
    ) {
        // ── Critère ───────────────────────────────────────────────────────
        // Une playlist a en plus SON propre ordre (position choisie), proposé en premier et par défaut.
        keysFor(tab).forEach { key ->
            val selected = sort.key == key
            ContextMenuItem(
                icon = if (selected) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked,
                label = keyLabelText(tab, key),
                tint = if (selected) MaterialTheme.colorScheme.primary else null,
                onClick = { if (!selected) pick(sort.copy(key = key), keyLabel(tab, key)) },
            )
        }

        ContextMenuDivider()

        // ── Ordre ─────────────────────────────────────────────────────────
        listOf(false, true).forEach { descending ->
            val selected = sort.descending == descending
            ContextMenuItem(
                icon = if (selected) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked,
                label = orderLabelText(sort.key, descending),
                tint = if (selected) MaterialTheme.colorScheme.primary else null,
                onClick = { if (!selected) pick(sort.copy(descending = descending), orderLabel(sort.key, descending)) },
            )
        }
    }
}

/** Critères proposés par sous-page (ordre d'affichage). Pistes et playlist : les mêmes (la playlist ajoute son propre ordre). */
private fun keysFor(tab: Int): List<AudioSortKey> = when (tab) {
    AudioTab.PLAYLIST -> listOf(
        AudioSortKey.MANUAL, AudioSortKey.ALPHA, AudioSortKey.TITLE, AudioSortKey.ARTIST, AudioSortKey.ALBUM,
        AudioSortKey.RECENT, AudioSortKey.ADDED, AudioSortKey.DURATION, AudioSortKey.YEAR, AudioSortKey.SIZE, AudioSortKey.QUALITY,
    )
    AudioTab.TRACKS -> listOf(
        AudioSortKey.ALPHA, AudioSortKey.TITLE, AudioSortKey.ARTIST, AudioSortKey.ALBUM,
        AudioSortKey.RECENT, AudioSortKey.ADDED, AudioSortKey.DURATION, AudioSortKey.YEAR, AudioSortKey.SIZE, AudioSortKey.QUALITY,
    )
    AudioTab.ARTISTS -> listOf(AudioSortKey.ALPHA, AudioSortKey.COUNT, AudioSortKey.RECENT, AudioSortKey.ADDED, AudioSortKey.DURATION)
    AudioTab.ALBUMS -> listOf(
        AudioSortKey.ALPHA, AudioSortKey.ARTIST, AudioSortKey.YEAR, AudioSortKey.COUNT,
        AudioSortKey.RECENT, AudioSortKey.ADDED, AudioSortKey.DURATION,
    )
    else -> listOf(AudioSortKey.ALPHA, AudioSortKey.COUNT, AudioSortKey.RECENT, AudioSortKey.ADDED, AudioSortKey.DURATION)
}

// ── Textes AFFICHÉS (traduits) — les fonctions françaises plus bas ne servent qu'aux LOGS ──────────

@Composable
private fun keyLabelText(tab: Int, key: AudioSortKey): String = stringResource(
    when (key) {
        AudioSortKey.MANUAL -> R.string.sort_playlist_order
        AudioSortKey.ALPHA -> when (tab) {
            AudioTab.TRACKS, AudioTab.PLAYLIST -> R.string.sort_key_filename
            AudioTab.ARTISTS -> R.string.sort_key_artist
            AudioTab.ALBUMS -> R.string.sort_key_album
            else -> R.string.sort_key_genre
        }
        AudioSortKey.RECENT -> R.string.sort_key_recent
        AudioSortKey.DURATION -> if (tab == AudioTab.TRACKS || tab == AudioTab.PLAYLIST) R.string.sort_key_duration else R.string.sort_key_total_duration
        AudioSortKey.TITLE -> R.string.sort_key_title
        AudioSortKey.ARTIST -> R.string.sort_key_artist
        AudioSortKey.ALBUM -> R.string.sort_key_album
        AudioSortKey.YEAR -> R.string.sort_key_year
        AudioSortKey.ADDED -> R.string.sort_key_added
        AudioSortKey.SIZE -> R.string.sort_key_size
        AudioSortKey.QUALITY -> R.string.sort_key_quality
        AudioSortKey.COUNT -> R.string.sort_key_count
    },
)

@Composable
private fun orderLabelText(key: AudioSortKey, descending: Boolean): String = stringResource(
    when (key) {
        AudioSortKey.MANUAL -> if (descending) R.string.sort_key_playlist_order_desc else R.string.sort_key_playlist_order_asc
        AudioSortKey.ALPHA, AudioSortKey.TITLE, AudioSortKey.ARTIST, AudioSortKey.ALBUM ->
            if (descending) R.string.sort_dir_alpha_desc else R.string.sort_dir_alpha_asc
        AudioSortKey.RECENT, AudioSortKey.ADDED -> if (descending) R.string.sort_dir_recent_desc else R.string.sort_dir_recent_asc
        AudioSortKey.DURATION -> if (descending) R.string.sort_dir_duration_desc else R.string.sort_dir_duration_asc
        AudioSortKey.YEAR -> if (descending) R.string.sort_dir_year_desc else R.string.sort_dir_year_asc
        AudioSortKey.SIZE -> if (descending) R.string.sort_dir_size_desc else R.string.sort_dir_size_asc
        AudioSortKey.QUALITY -> if (descending) R.string.sort_dir_quality_desc else R.string.sort_dir_quality_asc
        AudioSortKey.COUNT -> if (descending) R.string.sort_dir_count_desc else R.string.sort_dir_count_asc
    },
)

@Composable
private fun summaryText(tab: Int, sort: AudioSort): String = stringResource(
    R.string.sort_summary,
    keyLabelText(tab, sort.key),
    stringResource(if (sort.descending) R.string.sort_order_descending else R.string.sort_order_ascending),
)

/** (LOGS, en français) Libellé du critère, adapté à la sous-page (le tri alphabétique porte sur un champ différent par page). */
private fun keyLabel(tab: Int, key: AudioSortKey): String = when (key) {
    AudioSortKey.MANUAL -> "Ordre de la playlist"
    AudioSortKey.ALPHA -> when (tab) {
        AudioTab.TRACKS, AudioTab.PLAYLIST -> "Alphabétique · nom du fichier"
        AudioTab.ARTISTS -> "Alphabétique · artiste"
        AudioTab.ALBUMS -> "Alphabétique · album"
        else -> "Alphabétique · genre"
    }
    AudioSortKey.RECENT -> "Récence · date de modification"
    AudioSortKey.DURATION -> if (tab == AudioTab.TRACKS || tab == AudioTab.PLAYLIST) "Durée" else "Durée totale"
    AudioSortKey.TITLE -> "Alphabétique · titre"
    AudioSortKey.ARTIST -> "Alphabétique · artiste"
    AudioSortKey.ALBUM -> "Alphabétique · album"
    AudioSortKey.YEAR -> "Année"
    AudioSortKey.ADDED -> "Date d'ajout"
    AudioSortKey.SIZE -> "Taille du fichier"
    AudioSortKey.QUALITY -> "Qualité audio (débit)"
    AudioSortKey.COUNT -> "Nombre de pistes"
}

private fun orderLabel(key: AudioSortKey, descending: Boolean): String = when (key) {
    AudioSortKey.MANUAL -> if (descending) "Décroissant · de la dernière à la première" else "Croissant · ordre d'origine"
    AudioSortKey.ALPHA, AudioSortKey.TITLE, AudioSortKey.ARTIST, AudioSortKey.ALBUM ->
        if (descending) "Décroissant · Z → A" else "Croissant · A → Z"
    AudioSortKey.RECENT, AudioSortKey.ADDED -> if (descending) "Décroissant · plus récent d'abord" else "Croissant · plus ancien d'abord"
    AudioSortKey.DURATION -> if (descending) "Décroissant · plus long d'abord" else "Croissant · plus court d'abord"
    AudioSortKey.YEAR -> if (descending) "Décroissant · plus récente d'abord" else "Croissant · plus ancienne d'abord"
    AudioSortKey.SIZE -> if (descending) "Décroissant · plus lourd d'abord" else "Croissant · plus léger d'abord"
    AudioSortKey.QUALITY -> if (descending) "Décroissant · meilleure qualité d'abord" else "Croissant · plus faible qualité d'abord"
    AudioSortKey.COUNT -> if (descending) "Décroissant · le plus de pistes d'abord" else "Croissant · le moins de pistes d'abord"
}

/** Résumé court (sous-titre du panneau et journal) : « Alphabétique · nom du fichier — croissant ». */
private fun summary(tab: Int, sort: AudioSort): String =
    "${keyLabel(tab, sort.key)} — ${if (sort.descending) "décroissant" else "croissant"}"