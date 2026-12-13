package com.fostiva.app.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.fostiva.app.ui.audio.FallbackArtwork
import com.fostiva.app.ui.audio.fallbackColor
import coil.request.ImageRequest
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.ui.audio.LocalUiLog
import com.fostiva.app.ui.theme.ArtworkPaletteExtractor

/**
 * Barre mini-player persistante affichée sous tous les onglets sauf [PlayerScreen].
 *
 * FIX — Bouton Précédent manquant :
 *   Le mini-player n'avait que ⏸/▶ et ⏭.
 *   Ajout de ⏮ (SkipPrevious) à gauche du play/pause.
 *   Ordre final : ⏮  ⏸/▶  ⏭
 *
 * CORRECTIF — « bande » et « trou » autour du mini-lecteur :
 *   - La bande vide au-dessus de la barre ne venait PAS d'ici mais de Scaffolds imbriqués dans les écrans
 *     (voir FostivaApp : consumeWindowInsets). Rien à changer côté style ici.
 *   - Il n'y a plus qu'UNE seule AnimatedVisibility (celle de ce composable ; l'ancienne, dans FostivaApp,
 *     doublait celle-ci). [visible] la pilote.
 *   - Sur l'onglet Lecture, FostivaApp ne compose plus du tout le mini-lecteur (aucune animation de sortie) :
 *     la hauteur de la zone de contenu ne change donc pas pendant ~300 ms pendant que PlayerScreen s'affiche.
 *   - Le dernier morceau est mémorisé pour que l'animation de sortie (arrêt de la lecture) ne se joue pas
 *     sur une barre vide.
 *
 * @param visible      false = la barre glisse hors de l'écran (ex. plus aucun morceau en cours).
 * @param onPrevious   Revenir à la piste précédente (ou début si > 3s).
 */
@Composable
fun MiniPlayer(
    currentSong     : Song?,
    visible         : Boolean,
    isPlaying       : Boolean,
    progressFraction: Float,
    palette         : ArtworkPaletteExtractor.ArtworkPalette,
    onBarClick      : () -> Unit,
    onPlayPause     : () -> Unit,
    onNext          : () -> Unit,
    onPrevious      : () -> Unit,
    modifier        : Modifier = Modifier,
) {
    val log = LocalUiLog.current

    // Dernier morceau non nul : sert uniquement à finir l'animation de sortie sans afficher une barre vide.
    var lastSong by remember { mutableStateOf(currentSong) }
    if (currentSong != null && currentSong != lastSong) lastSong = currentSong
    val shownSong = currentSong ?: lastSong
    val show = visible && shownSong != null

    LaunchedEffect(show) {
        log("MiniPlayer", if (show) "mini-lecteur affiché (animation d'entrée) — morceau='${shownSong?.displayTitle?.take(40)}'"
        else "mini-lecteur masqué (animation de sortie)")
    }

    AnimatedVisibility(
        visible = show,
        enter   = slideInVertically { it } + fadeIn(),
        exit    = slideOutVertically { it } + fadeOut(),
        modifier = modifier,
    ) {
        val currentSong = shownSong ?: return@AnimatedVisibility

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f))
                .clickable(onClick = onBarClick),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                // Pochette — CORRECTIF : sans pochette (ou si elle est illisible), on affiche le même carré coloré avec la note
                // que dans Audio › Chansons (au lieu d'un trou vide).
                MiniPlayerArtwork(song = currentSong, onLog = log)

                Spacer(modifier = Modifier.width(12.dp))

                // Titre & artiste
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text     = currentSong.displayTitle,
                        style    = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (currentSong.artist.isNotBlank()) {
                        Text(
                            text  = currentSong.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // FIX : bouton Précédent ajouté
                IconButton(onClick = onPrevious) {
                    Icon(
                        imageVector        = Icons.Rounded.SkipPrevious,
                        contentDescription = stringResource(R.string.player_previous),
                        tint               = MaterialTheme.colorScheme.onSurface,
                    )
                }

                // Play / Pause
                IconButton(onClick = onPlayPause) {
                    Icon(
                        imageVector        = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(if (isPlaying) R.string.player_pause else R.string.player_play),
                        tint               = MaterialTheme.colorScheme.onSurface,
                    )
                }

                // Suivant
                IconButton(onClick = onNext) {
                    Icon(
                        imageVector        = Icons.Rounded.SkipNext,
                        contentDescription = stringResource(R.string.player_next),
                        tint               = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            // Barre de progression
            LinearProgressIndicator(
                progress   = progressFraction.coerceIn(0f, 1f),
                modifier   = Modifier.fillMaxWidth().height(2.dp),
                color      = palette.accent,
                trackColor = palette.accent.copy(alpha = 0.2f),
            )
        }
    }
}

/**
 * Pochette du mini-lecteur (44 dp, coins arrondis de 8 dp). Même logique que la liste des chansons ([FallbackArtwork] + couleur
 * dérivée de `fallbackPaletteIndex`) : le carré coloré avec la note s'affiche tout de suite s'il n'y a pas de pochette, pendant
 * le chargement, et si le fichier est corrompu ou supprimé — jamais de zone vide.
 */
@Composable
private fun MiniPlayerArtwork(song: Song, onLog: (String, String) -> Unit) {
    val size = 44.dp
    val color = remember(song.id) { fallbackColor(song.fallbackPaletteIndex) }
    val hasPath = !song.artworkPath.isNullOrBlank()
    LaunchedEffect(song.id, hasPath) {
        if (!hasPath) onLog("MiniPlayer", "pas de pochette pour '${song.displayTitle.take(40)}' → carré coloré avec la note (palette #${song.fallbackPaletteIndex})")
    }
    if (!hasPath) {
        FallbackArtwork(color = color, size = size, isPlaying = false)
        return
    }
    val cacheKey = "artwork_${song.id}_${song.lastModifiedAt}"
    SubcomposeAsyncImage(
        model = ImageRequest.Builder(LocalContext.current)
            .data(song.artworkPath)
            .memoryCacheKey(cacheKey)
            .diskCacheKey(cacheKey)
            .crossfade(true)
            .build(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp)),
        error = { FallbackArtwork(color = color, size = size, isPlaying = false) },
        loading = { FallbackArtwork(color = color, size = size, isPlaying = false) },
    )
}