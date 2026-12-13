package com.fostiva.app.ui.audio

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.fostiva.app.R
import com.fostiva.app.util.rememberArtworkReloadGeneration
import coil.request.ImageRequest
import com.fostiva.app.data.model.Song
import com.fostiva.app.ui.theme.ArtworkGradients
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.util.DurationFormatter
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Ligne représentant une chanson dans une liste.
 *
 * ════════════════════════════════════════════════════════════════════
 * CORRECTION ICÔNES IDENTIQUES — Cache Coil par song.id
 * ════════════════════════════════════════════════════════════════════
 *
 * PROBLÈME :
 *   Coil construit sa clé de cache mémoire ET disque depuis l'URL/path
 *   de l'image. Toutes les chansons dont artworkPath == "/cache/artwork/0.jpg"
 *   (fichier corrompu des anciens scans) partagent la MÊME entrée Coil.
 *   → Coil charge une fois "0.jpg" → sert le même bitmap pour toutes.
 *
 * FIX — diskCacheKey et memoryCacheKey = "artwork_${song.id}" :
 *   Chaque chanson a sa propre clé de cache Coil basée sur son ID Room.
 *   Même si artworkPath est identique pour deux chansons, Coil maintient
 *   deux entrées distinctes → les images ne se partagent plus.
 *
 *   Quand artworkPath change en DB (null → chemin réel après recalcul),
 *   la clé "artwork_${song.id}" est différente de l'ancienne clé de fichier
 *   → Coil recharge depuis le disque (pas depuis le cache mémoire corrompu).
 *
 * EFFET SECONDAIRE POSITIF :
 *   Même après la purge de "0.jpg" et le recalcul des artworks, les chansons
 *   dont artworkPath est encore null (pas d'artwork embarqué dans le fichier)
 *   affichent leur couleur de fallback UNIQUE basée sur fallbackPaletteIndex.
 *   → Plus d'icône identique même pour les chansons sans artwork.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU — SÉLECTION MULTIPLE (appui prolongé)
 * ════════════════════════════════════════════════════════════════════
 * @param onLongClick    Appui prolongé (vibration courte) — démarre/étend une sélection.
 *                       null = comportement d'origine (simple clic uniquement).
 * @param selectionMode  true = une sélection est en cours dans cet écran : le ⋮ est
 *                       remplacé par la pastille [SelectionCircle] (plein+check / vide).
 * @param selected       Cette ligne est cochée (fond teinté + pastille pleine).
 * @param trailingLabel  Petit texte sous la durée (ex. "il y a 5 min" dans l'historique) ;
 *                       contrairement à [trailingContent], le ⋮ reste affiché.
 * @param swipeToQueue   Active le glissé vers la DROITE « Ajouter à la file de lecture » (voir ci-dessous). Actif par
 *                       défaut ; il ne fonctionne que si [LocalSongQueueAdder] est fourni (FostivaApp le retire sur
 *                       l'onglet Lecture, donc la file de lecture elle-même n'est pas concernée) et jamais pendant
 *                       une sélection.
 *
 * GLISSÉ VERS LA DROITE → FILE DE LECTURE : une pastille « Ajouter à la file de lecture » se dévoile sous la ligne à
 * mesure qu'elle glisse ; au-delà du seuil elle se met en évidence (petit retour haptique) ; au relâchement la
 * chanson est ajoutée à la file, la ligne revient en place et un toast confirme. En deçà du seuil, rien n'est ajouté.
 * Composant commun à toutes les listes de chansons (Audio et ses sous-pages, historique, playlists) : un seul endroit.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongListItem(
    song: Song,
    isPlaying: Boolean = false,
    showArtwork: Boolean = true,
    artworkSize: Dp = 48.dp,
    onClick: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingContent: (@Composable () -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    trailingLabel: String? = null,
    swipeToQueue: Boolean = true,
) {
    val accentColor = if (isPlaying) BrandPrimary else MaterialTheme.colorScheme.onSurface
    val haptic = LocalHapticFeedback.current

    // ── Glissé vers la droite : ajout à la file de lecture (composant commun : voir [SwipeToQueueBox]) ──
    val queueAdder = LocalSongQueueAdder.current
    val swipeActive = swipeToQueue && queueAdder != null && !selectionMode

    SwipeToQueueBox(
        enabled = swipeActive,
        gestureKey = song.id,
        logDescription = "chanson ajoutée à la file de lecture par glissé vers la droite : « ${song.displayTitle.take(40)} » (id=${song.id})",
        onTrigger = { queueAdder?.invoke(song) },
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(if (selected) BrandPrimary.copy(alpha = 0.12f) else Color.Transparent)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick?.let { longClick ->
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            longClick()
                        }
                    },
                )
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (showArtwork) {
                ArtworkThumbnail(
                    song      = song,
                    size      = artworkSize,
                    isPlaying = isPlaying,
                )
                Spacer(modifier = Modifier.width(12.dp))
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text     = song.displayTitle,
                    style    = MaterialTheme.typography.titleMedium,
                    color    = accentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text     = buildSubtitle(song),
                    style    = MaterialTheme.typography.bodySmall,
                    color    = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Durée (+ libellé secondaire éventuel, empilé dessous pour rester compact)
            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Text(
                    text  = DurationFormatter.format(song.durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (trailingLabel != null) {
                    Text(
                        text  = trailingLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            when {
                // Sélection en cours : rond plein+check / rond vide, à droite du morceau
                selectionMode -> SelectionCircle(
                    selected = selected,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                trailingContent != null -> trailingContent()
                else -> IconButton(onClick = onMoreClick) {
                    Icon(
                        imageVector        = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.action_more_options),
                        tint               = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// ─── Glissé vers la droite : ajout à la file de lecture ───────────────────────

/**
 * Action « ajouter cette chanson à la file de lecture », fournie par FostivaApp aux onglets Audio et Listes.
 * `null` (valeur par défaut, et valeur sur l'onglet Lecture) = glissé désactivé : la file de lecture elle-même et les
 * écrans qui ne la fournissent pas ne réagissent donc pas au glissé.
 */
val LocalSongQueueAdder = staticCompositionLocalOf<((Song) -> Unit)?> { null }

/** Distance (dp) à partir de laquelle relâcher ajoute la chanson ; et glissé maximal de la ligne. */
private const val SWIPE_TRIGGER_DP = 80
private const val SWIPE_MAX_DP = 112

/**
 * Conteneur « GLISSÉ VERS LA DROITE → ajouter à la file de lecture » — extrait de [SongListItem] pour être réutilisé
 * tel quel par toute ligne qui veut ce geste (chansons, et artistes / albums / genres de l'historique de recherche).
 *
 * Une pastille « Ajouter à la file de lecture » se dévoile sous le contenu à mesure qu'il glisse ; au-delà du seuil
 * elle se met en évidence (petit retour haptique) ; au relâchement [onTrigger] est appelé, le contenu revient en place
 * et un toast ([toastRes]) confirme. En deçà du seuil, rien n'est ajouté. [logDescription] (français) est écrit dans le
 * journal commun au déclenchement.
 *
 * @param enabled     false = aucun geste (sélection en cours, onglet Lecture…).
 * @param gestureKey  clé de réinitialisation du geste (ex. identifiant de la chanson).
 */
@Composable
fun SwipeToQueueBox(
    enabled: Boolean,
    onTrigger: () -> Unit,
    logDescription: String,
    modifier: Modifier = Modifier,
    @StringRes toastRes: Int = R.string.toast_song_added_to_queue,
    gestureKey: Any? = Unit,
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val log = LocalUiLog.current
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    val triggerPx = with(density) { SWIPE_TRIGGER_DP.dp.toPx() }
    val maxPx = with(density) { SWIPE_MAX_DP.dp.toPx() }
    val armed = offsetX.value >= triggerPx
    val currentTrigger by rememberUpdatedState(onTrigger)
    val currentLog by rememberUpdatedState(logDescription)

    // Le contenu revient en place si le glissé devient indisponible (ex. une sélection démarre en cours de geste).
    LaunchedEffect(enabled) { if (!enabled) offsetX.snapTo(0f) }
    // Petit « clic » haptique au moment où le seuil est franchi (signale que relâcher ajoutera la chanson).
    LaunchedEffect(armed) { if (armed) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }

    val swipeModifier = if (enabled) {
        Modifier.pointerInput(gestureKey) {
            detectHorizontalDragGestures(
                onDragEnd = {
                    val fire = offsetX.value >= triggerPx
                    scope.launch { offsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) }
                    if (fire) {
                        currentTrigger()
                        Toast.makeText(context, toastRes, Toast.LENGTH_SHORT).show()
                        log("Glissé", currentLog)
                    } else if (offsetX.value > 0f) {
                        log("Glissé", "glissé relâché avant le seuil (${offsetX.value.roundToInt()} px < ${triggerPx.roundToInt()} px) → rien ajouté")
                    }
                },
                onDragCancel = { scope.launch { offsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) } },
                onHorizontalDrag = { change, dragAmount ->
                    change.consume()
                    // Uniquement vers la droite : jamais de décalage négatif.
                    scope.launch { offsetX.snapTo((offsetX.value + dragAmount).coerceIn(0f, maxPx)) }
                },
            )
        }
    } else Modifier

    Box(modifier = modifier.fillMaxWidth()) {
        // Pastille dévoilée à gauche au fur et à mesure du glissé (largeur = décalage du contenu).
        if (offsetX.value > 0f) {
            QueueSwipeReveal(
                widthDp  = with(density) { offsetX.value.toDp() },
                armed    = armed,
                modifier = Modifier.matchParentSize(),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .then(swipeModifier),
        ) { content() }
    }
}

/** Fond dévoilé sous la ligne pendant le glissé : icône « Ajouter à la file de lecture », plus marquée une fois le seuil franchi. */
@Composable
private fun QueueSwipeReveal(widthDp: Dp, armed: Boolean, modifier: Modifier = Modifier) {
    val iconScale by animateFloatAsState(targetValue = if (armed) 1.2f else 0.9f, label = "queueSwipeIconScale")
    Box(modifier = modifier) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxHeight()
                .width(widthDp)
                .clip(RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp))
                .background(BrandPrimary.copy(alpha = if (armed) 0.30f else 0.16f)),
        ) {
            Icon(
                imageVector        = Icons.Rounded.PlaylistAdd,
                contentDescription = stringResource(R.string.song_menu_add_to_queue),
                tint               = BrandPrimary,
                modifier           = Modifier
                    .padding(start = 20.dp)
                    .size(26.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                        alpha  = (widthDp.value / 56f).coerceIn(0f, 1f)   // apparaît progressivement
                    },
            )
        }
    }
}

// ─── Artwork thumbnail ────────────────────────────────────────────────────────

@Composable
private fun ArtworkThumbnail(
    song: Song,
    size: Dp,
    isPlaying: Boolean,
) {
    val fallbackColor = remember(song.id) { fallbackColor(song.fallbackPaletteIndex) }
    val context       = LocalContext.current

    // Clé de cache Coil unique par chanson — FIX icônes identiques
    // AJOUT (métadonnées) : lastModifiedAt change à chaque édition de pochette → le cache Coil se renouvelle.
    // AJOUT (rafraîchissement) : la génération change quand l'utilisateur tire la page Audio vers le bas → nouvelle requête.
    val reloadGen     = rememberArtworkReloadGeneration()
    val coilCacheKey  = "artwork_${song.id}_${song.lastModifiedAt}_r$reloadGen"

    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (!song.artworkPath.isNullOrBlank()) {
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(context)
                    .data(song.artworkPath)
                    // FIX : clé mémoire et disque basées sur song.id
                    // → chaque chanson a sa propre entrée de cache Coil
                    // → plus de partage accidentel entre chansons avec le même path
                    .memoryCacheKey(coilCacheKey)
                    .diskCacheKey(coilCacheKey)
                    .crossfade(true)
                    .build(),
                contentDescription = null,
                contentScale       = ContentScale.Crop,
                modifier = Modifier
                    .size(size)
                    .clip(RoundedCornerShape(8.dp)),
                error = {
                    // Artwork corrompu ou fichier supprimé → fallback coloré
                    FallbackArtwork(color = fallbackColor, size = size, isPlaying = isPlaying)
                },
                loading = {
                    // Pendant le chargement → fallback coloré immédiat (pas de flash blanc)
                    FallbackArtwork(color = fallbackColor, size = size, isPlaying = isPlaying)
                },
            )
        } else {
            // Pas d'artwork → fallback coloré immédiat
            FallbackArtwork(color = fallbackColor, size = size, isPlaying = isPlaying)
        }
    }
}

@Composable
internal fun FallbackArtwork(
    color: Color,
    size: Dp,
    isPlaying: Boolean,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector        = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint               = if (isPlaying) BrandPrimary else Color.White.copy(alpha = 0.8f),
            modifier           = Modifier.size(size * 0.45f),
        )
    }
}

// ─── Palette fallback : les 16 dégradés centralisés (ColorPalettes.kt), côté sombre ───────

/** Couleur du carré de remplacement d'un morceau sans pochette (partagée avec le mini-lecteur : même apparence partout). */
internal fun fallbackColor(index: Int): Color =
    ArtworkGradients.solid(index.coerceIn(0, ArtworkGradients.count - 1))

// ─── Subtitle ─────────────────────────────────────────────────────────────────

private fun buildSubtitle(song: Song): String =
    listOfNotNull(
        song.artist.takeIf { it.isNotBlank() },
        song.album.takeIf  { it.isNotBlank() },
    ).joinToString(" · ")