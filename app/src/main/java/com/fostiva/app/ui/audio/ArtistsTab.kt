package com.fostiva.app.ui.audio

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import com.fostiva.app.R
import com.fostiva.app.i18n.quantityString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.fostiva.app.util.rememberArtworkReloadGeneration
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fostiva.app.data.model.Song
import com.fostiva.app.util.ArtistEntry
import com.fostiva.app.viewmodel.AudioUiMemory
import com.fostiva.app.util.AudioLibraryIndex
import com.fostiva.app.util.CenteredArtwork
import com.fostiva.app.util.Listing

private const val PREVIEW_COUNT = 4

/**
 * Sub-tab inside [AudioScreen] showing artists with an avatar and album count.
 *
 * Each row:
 *  - Circle avatar: pochette d'une chanson de l'artiste, recadrée au carré
 *    centré (util/CenteredArtwork.kt — ML Kit a été retiré : aucune donnée ne
 *    sort de l'appareil) — sinon, silhouette de personne blanche sur un fond coloré
 *    dérivé d'un hash (fallback, comportement d'origine).
 *  - Artist name (primary text)
 *  - Album count + track count (secondary text)
 *
 * Tapping a row navigates to the artist detail (album list).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU — FLÈCHE ▾ : APERÇU DES PREMIERS TITRES (même comportement que la sous-page Genres)
 * ════════════════════════════════════════════════════════════════════
 * - Appui sur la LIGNE : ouvre directement la page de l'artiste (inchangé).
 * - Appui sur la FLÈCHE (à droite, après le ⋮) : déplie les [PREVIEW_COUNT] premiers titres de l'artiste ; UN SEUL artiste
 *   est déplié à la fois (en déplier un replie l'autre).
 * - « Voir tout » (si l'artiste a plus de [PREVIEW_COUNT] titres) : ouvre la page de l'artiste (les genres, eux, déplient
 *   toute la liste sur place).
 * - Titres : tap = lecture (ou coche en mode sélection), appui prolongé = sélection multiple, ⋮ = menu du titre.
 * - L'artiste déplié est gardé dans [AudioUiMemory] : « retour » depuis la page de l'artiste retrouve la liste telle quelle.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU — AVATAR = POCHETTE DE CHANSON (au lieu d'une lettre)
 * ════════════════════════════════════════════════════════════════════
 * [ArtistEntry.artworkPath] retient la pochette de la première chanson de
 * l'artiste qui en possède une. [ArtistAvatar] en fait un recadrage carré
 * CENTRÉ via [CenteredArtwork] (recadrage classique : la détection de visage
 * ML Kit a été retirée pour ne dépendre d'aucun composant Google). Si l'artiste
 * n'a aucune pochette, ou si le décodage échoue, on retombe sur l'avatar silhouette ([PersonFallbackAvatar], EntityArtwork.kt)
 * d'origine — jamais de résultat "pire" qu'avant.
 *
 * ════════════════════════════════════════════════════════════════════
 * CHANGEMENTS (historique de recherche + avatar sans pochette)
 * ════════════════════════════════════════════════════════════════════
 * - AVATAR SANS POCHETTE : la première lettre du nom est remplacée par une SILHOUETTE de personne (buste) blanche sur un
 *   dégradé de couleur stable dérivé du nom ([PersonFallbackAvatar]) — partout où [ArtistAvatar] est utilisé (liste,
 *   en-tête de la page de l'artiste, historique de recherche).
 * - Le menu d'actions d'un artiste porte sa cible de recherche ([SearchTarget.Artist]) : « Ajouter à la file de
 *   lecture » depuis une recherche compte comme une recherche réussie.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU — ACTIONS GÉNÉRALISÉES SUR UN ARTISTE
 * ════════════════════════════════════════════════════════════════════
 * Chaque ligne a maintenant un ⋮ ; l'appui prolongé fait la même chose. Le menu
 * ([GroupMenuHost], même affichage que le ⋮ d'une chanson) s'applique à TOUTES les
 * chansons de l'artiste affichées dans cette liste (donc après filtre de recherche,
 * cohérent avec le nombre de pistes affiché sur la ligne).
 *
 * CORRECTION — artiste sans nom : la ligne, son menu d'actions et la page détail
 * affichaient un titre VIDE. On affiche maintenant [UNKNOWN_ARTIST_LABEL] (même libellé
 * que Song.displayArtist). La clé de regroupement reste le nom brut (""), donc la
 * navigation et le filtre de la page détail ne changent pas.
 *
 * ════════════════════════════════════════════════════════════════════
 * CHANGEMENTS (voir discussion — tri + recherche par sous-page)
 * ════════════════════════════════════════════════════════════════════
 * - Reçoit un [Listing] d'[ArtistEntry] DÉJÀ regroupé, filtré et trié par [AudioLibraryIndex]
 *   (hors thread principal). Plus de regroupement des morceaux dans le composable.
 * - La recherche d'une sous-page Artistes ne porte QUE sur le nom de l'artiste, et les nombres
 *   d'albums / pistes affichés sont ceux de l'artiste (plus ceux d'un sous-ensemble filtré) : une
 *   ligne s'affiche exactement comme sans recherche. Le ⋮ / l'appui prolongé agissent sur TOUTES
 *   les pistes de l'artiste.
 * - Tri alphabétique (croissant ou décroissant), récence ou durée totale : voir [AudioSortSheet].
 *   La barre alphabétique n'est affichée que si l'ordre est alphabétique.
 * - [listState] fourni par [AudioScreen] (position mémorisée pour le retour) ; [scrollKey] : la liste
 *   remonte en haut quand la requête ou le tri change.
 *
 * @param listing     Artistes à afficher (déjà filtrés / triés).
 * @param favouriteIds Favoris (pour "Ajouter/Retirer des favoris" du menu de groupe).
 * @param actions     Actions file / playlist / favori / partage (1..n chansons).
 * @param onArtistClick Navigate to artist detail.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistsTab(
    listing: Listing<ArtistEntry>,
    favouriteIds: Set<Long>,
    actions: SongActions,
    selection: SelectionState,
    memory: AudioUiMemory,
    onPlaySong: (Song) -> Unit,
    onGoToArtist: (Song) -> Unit,
    onGoToAlbum: (Song) -> Unit,
    onShowInfo: (Song) -> Unit,
    onArtistClick: (artistName: String) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    scrollKey: Any? = null,
) {
    val artists = listing.items
    val opened = memory.artistOpen
    val scope = rememberCoroutineScope()
    val log   = LocalUiLog.current

    ScrollToTopOnChange(scrollKey, listing) { listState.scrollToItem(0) }

    // NOUVEAU — menu d'actions de groupe (⋮ ou appui prolongé sur un artiste)
    var groupRequest by remember { mutableStateOf<GroupRequest?>(null) }

    // Menu ⋮ d'un titre de l'aperçu (même pattern que GenresTab)
    val menuSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var menuSong by remember { mutableStateOf<Song?>(null) }

    /** Nombre d'items LazyColumn d'un artiste dans son état ACTUEL (ligne + titres d'aperçu + « Voir tout »). */
    fun itemCount(a: ArtistEntry): Int {
        if (opened[a.name] != true) return 1
        return 1 + minOf(a.songs.size, PREVIEW_COUNT) + (if (a.songs.size > PREVIEW_COUNT) 1 else 0)
    }

    // Barre alphabétique : seulement en ordre alphabétique ; lettres dans l'ordre affiché ('#' exclu).
    val letters = remember(artists, listing.alphabetical) {
        if (!listing.alphabetical) emptyList()
        else artists.map { it.letter }.filter { it != '#' }.distinct()
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            artists.forEach { artist ->
                val isOpen = opened[artist.name] == true
                item(key = "artist_${artist.name}") {
                    ArtistRow(
                        artist      = artist.label,
                        albumCount  = artist.albumCount,
                        trackCount  = artist.trackCount,
                        artworkPath = artist.artworkPath,
                        expanded    = isOpen,
                        onToggle    = {
                            if (isOpen) {
                                opened[artist.name] = false
                                log("Artistes", "flèche ▴ : aperçu de « ${artist.label} » replié")
                            } else {
                                // Un seul artiste déplié à la fois : les autres se referment.
                                val others = opened.filterValues { it }.keys.filter { it != artist.name }
                                val position = artists.indexOfFirst { it.name == artist.name }
                                var collapsedAbove = false
                                others.forEach { other ->
                                    opened[other] = false
                                    if (artists.indexOfFirst { it.name == other } in 0 until position) collapsedAbove = true
                                }
                                opened[artist.name] = true
                                log("Artistes", "flèche ▾ : aperçu de « ${artist.label} » déplié (${minOf(artist.songs.size, PREVIEW_COUNT)}/${artist.songs.size} titres)" +
                                        if (others.isNotEmpty()) " — replié automatiquement : ${others.joinToString()}" else "")
                                // Un artiste PLUS HAUT s'est refermé : la liste s'est raccourcie sous le doigt, on recale la ligne dépliée en haut.
                                if (collapsedAbove) {
                                    val headerIndex = artists.takeWhile { it.name != artist.name }.sumOf { itemCount(it) }
                                    scope.launch { listState.animateScrollToItem(headerIndex) }
                                }
                            }
                        },
                        onClick     = { onArtistClick(artist.name) },
                        onMore      = {
                            log("Artistes", "⋮ sur l'artiste « ${artist.label} » (${artist.songs.size} pistes) → menu d'actions")
                            groupRequest = GroupRequest(artist.label, artist.songs, searchTarget = SearchTarget.Artist(artist.name))
                        },
                        onLongPress = {
                            log("Artistes", "appui prolongé sur l'artiste « ${artist.label} » (${artist.songs.size} pistes) → menu d'actions")
                            groupRequest = GroupRequest(artist.label, artist.songs, searchTarget = SearchTarget.Artist(artist.name))
                        },
                    )
                    if (isOpen) Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                }

                if (isOpen) {
                    items(artist.songs.take(PREVIEW_COUNT), key = { "artist_${artist.name}_song_${it.id}" }) { song ->
                        SongListItem(
                            song = song,
                            onClick = { if (selection.isActive) selection.toggle(song) else onPlaySong(song) },
                            onMoreClick = { menuSong = song },
                            onLongClick = { selection.toggle(song) },
                            selectionMode = selection.isActive,
                            selected = selection.isSelected(song.id),
                        )
                    }
                    if (artist.songs.size > PREVIEW_COUNT) {
                        item(key = "artist_${artist.name}_all") {
                            TextButton(
                                onClick = {
                                    log("Artistes", "« Voir tout » sur « ${artist.label} » → page de l'artiste (${artist.songs.size} titres)")
                                    onArtistClick(artist.name)
                                },
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, bottom = 4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.audio_genre_see_all_more, artist.songs.size - PREVIEW_COUNT),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    item(key = "artist_${artist.name}_end") { Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)) }
                }
            }
        }

        AlphaScrollBar(
            listState = listState,
            letters   = letters,
            onLetterSelected = { letter ->
                // Index réel dans la LazyColumn : un artiste déplié occupe plusieurs items.
                var idx = 0
                for (a in artists) {
                    if (a.letter == letter) { scope.launch { listState.scrollToItem(idx) }; break }
                    idx += itemCount(a)
                }
            },
        )
    }

    // ── Menu contextuel d'un titre de l'aperçu ────────────────────────────────
    menuSong?.let { song ->
        SongContextMenu(
            song = song,
            sheetState = menuSheetState,
            isFavourite = song.id in favouriteIds,
            onDismiss = { scope.launch { menuSheetState.hide() }.invokeOnCompletion { menuSong = null } },
            onAddToQueue = { actions.onAddToQueue(listOf(song)) },
            onAddToPlaylist = { actions.onAddToPlaylist(listOf(song)) },
            onToggleFavourite = { actions.onSetFavourite(listOf(song), song.id !in favouriteIds) },
            onGoToArtist = { onGoToArtist(song) },
            onGoToAlbum = { onGoToAlbum(song) },
            onShare = { actions.onShare(listOf(song)) },
            onShowInfo = { onShowInfo(song) },
        )
    }

    GroupMenuHost(
        request = groupRequest,
        actions = actions,
        favouriteIds = favouriteIds,
        onClose = { groupRequest = null },
    )
}

// ─── Artist row ───────────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ArtistRow(
    artist: String,
    albumCount: Int,
    trackCount: Int,
    artworkPath: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    onClick: () -> Unit,
    onMore: () -> Unit,
    onLongPress: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                },
            )
            .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
    ) {
        // Avatar
        ArtistAvatar(name = artist, artworkPath = artworkPath)

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = buildString {
                if (albumCount > 0) append(quantityString(R.plurals.count_albums, albumCount, albumCount))
                if (albumCount > 0 && trackCount > 0) append(" · ")
                if (trackCount > 0) append(quantityString(R.plurals.count_tracks, trackCount, trackCount))
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // NOUVEAU — ⋮ : actions généralisées sur l'artiste
        IconButton(onClick = onMore) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.audio_more_options_for_cd, artist),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // NOUVEAU — flèche à droite : aperçu des premiers titres (la ligne, elle, ouvre la page de l'artiste)
        IconButton(onClick = onToggle) {
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = stringResource(if (expanded) R.string.audio_genre_collapse_cd else R.string.audio_genre_expand_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Libellé affiché pour les chansons dont l'artiste est vide (même texte que Song.displayArtist). */
internal const val UNKNOWN_ARTIST_LABEL = AudioLibraryIndex.UNKNOWN_ARTIST_LABEL

private val ARTIST_AVATAR_SIZE = 44.dp

/**
 * Non `private` — réutilisé par [ArtistDetailScreen] pour l'en-tête (même
 * icône que dans la liste, juste agrandie), afin de ne jamais dupliquer la
 * logique de recadrage.
 */
@Composable
fun ArtistAvatar(name: String, artworkPath: String?, size: androidx.compose.ui.unit.Dp = ARTIST_AVATAR_SIZE) {
    // AJOUT (rafraîchissement) : le recadrage est refait quand l'utilisateur tire la page Audio vers le bas.
    val reloadGen = rememberArtworkReloadGeneration()
    // Pas de pochette du tout pour cet artiste → avatar silhouette direct,
    // aucun travail de décodage à faire.
    if (artworkPath.isNullOrBlank()) {
        PersonFallbackAvatar(name = name, size = size)
        return
    }

    // État du recadrage centré, recalculé par pochette.
    var croppedBitmap by remember(artworkPath, reloadGen) { mutableStateOf<Bitmap?>(null) }
    var loadFailed  by remember(artworkPath, reloadGen) { mutableStateOf(false) }

    val uiLog = LocalUiLog.current
    LaunchedEffect(artworkPath, reloadGen) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                CenteredArtwork.loadCenteredSquare(artworkPath) { reason ->
                    uiLog("Artistes", "avatar « $name » : $reason → avatar silhouette")
                }
            }.getOrNull()
        }
        if (result != null) croppedBitmap = result else loadFailed = true
    }

    val bitmap = croppedBitmap
    if (bitmap != null) {
        Image(
            bitmap             = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale       = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(CircleShape),
        )
    } else {
        // Pendant le décodage OU si le fichier est illisible
        // (loadFailed) → avatar silhouette, jamais de trou vide à l'écran.
        PersonFallbackAvatar(name = name, size = size)
    }
}