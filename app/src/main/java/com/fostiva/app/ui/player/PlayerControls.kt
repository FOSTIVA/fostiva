package com.fostiva.app.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fostiva.app.ui.tutorial.TutorialTarget
import com.fostiva.app.ui.tutorial.tutorialTarget
import com.fostiva.app.R
import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.ShuffleMode

/**
 * Contrôles de transport du lecteur — disposition 2 lignes.
 *
 * Ligne 1 (secondaire, SpaceBetween) :
 *   [Queue]   [Shuffle]             [Repeat]
 *    gauche     centre               droite
 *
 * Ligne 2 (principale, SpaceEvenly) :
 *     [⏮]   [-10s]   [⏸/▶]   [+10s]   [⏭]
 * Ligne 3 (sous la ligne 2) :
 *   [Minuteur]        [♥]        [⋮]
 *   (à gauche)      (centré)   (à droite)
 *
 * ════════════════════════════════════════════════════════════════════
 * CORRECTIONS
 * ════════════════════════════════════════════════════════════════════
 *
 * 1. BOUTON FAVORI (♥) SOUS LA LIGNE ▶/⏸ :
 *    Placé volontairement HORS de la ligne 2 (pas empilé dans une Column
 *    avec ▶/⏸) : l'empiler y ajoutait de la hauteur à cet enfant précis,
 *    et comme la Row se centre verticalement sur son enfant le plus haut,
 *    ça décalait ▶/⏸ (et tout ce qui l'entoure) vers le haut par rapport
 *    à ⏮/-10s/+10s/⏭ — les 5 boutons de la ligne 2 n'étaient alors plus
 *    alignés entre eux. Fix : le cœur est un élément à part, juste après
 *    la Row, centré horizontalement dans la Column parente — la ligne 2
 *    étant symétrique de part et d'autre de ▶/⏸, ce centre coïncide
 *    naturellement avec le centre du bouton ▶/⏸. La bascule favori
 *    appelle [onToggleFavourite] (câblé côté PlayerScreen sur
 *    PlayerViewModel.toggleCurrentSongFavourite, qui délègue à
 *    toggleFavorite() — même mécanisme que le menu ⋮ de la page Audio,
 *    synchronisé en temps réel avec la playlist "❤ Favoris").
 *
 * 2. BOUTONS -10s / +10s :
 *    Ajoutés entre [précédent]↔[-10s]↔[▶/⏸]↔[+10s]↔[suivant]. Appellent
 *    [onSkipBackward]/[onSkipForward] (câblés sur
 *    PlayerViewModel.skipBy(-10_000)/skipBy(+10_000)), qui bornent déjà
 *    la position entre 0 et la durée réelle du morceau (voir le
 *    commentaire de skipBy dans PlayerViewModel — jamais de position
 *    négative, jamais au-delà de la fin de la piste).
 *
 * 3. "OVALE" AU-DESSUS DE L'ICÔNE SHUFFLE/DJ IA SUPPRIMÉ :
 *    [ShuffleButton] affichait un petit badge [Surface] en forme de
 *    pilule/ovale ("●" en mode Aléatoire, "AI"/"…" en mode DJ IA)
 *    superposé au bas de l'icône. Supprimé entièrement : seule l'icône
 *    (flèches croisées ou étoiles) reste visible, sa couleur (active/
 *    inactive) suffisant déjà à indiquer l'état.
 *
 * 4. BOUTON MINUTEUR (voir discussion — minuteur d'arrêt) :
 *    Placé sur la MÊME rangée que le ♥ (alignement horizontal) et au bord droit, dans la MÊME
 *    colonne que le bouton Répéter de la ligne 1 (alignement vertical). Garanti par construction,
 *    sans valeur « magique » : la rangée du ♥ reçoit le même retrait horizontal (4 dp) que la
 *    ligne 1, et [SleepTimerButton] fait 48 dp de large comme l'IconButton de Répéter → les deux
 *    centres coïncident. Le ♥, lui, reste centré dans cette rangée (Box + Alignment.Center), donc
 *    toujours sous ▶/⏸. Aucun minuteur : icône chronomètre ; minuteur en cours : l'icône est
 *    remplacée par « H:MM » (voir [SleepTimerButton]).
 *    PlayerControls reste « bête » : il reçoit [sleepTimerMinutes], [sleepTimerSongs] et [onOpenSleepTimer], la
 *    logique du minuteur vit dans SleepTimerManager.
 *
 * 5. ⋮ ACTIONS DU MORCEAU EN COURS + MINUTEUR DÉPLACÉ À GAUCHE (voir discussion — métadonnées) :
 *    Le bouton minuteur passe au bord GAUCHE de la rangée du ♥ (symétrique de son ancienne position),
 *    sous le bouton File de lecture de la ligne 1 : mêmes 4 dp de retrait + même largeur de 48 dp →
 *    centres alignés verticalement, comme avant côté droit. Sa place à droite (sous Répéter) est prise
 *    par un bouton « trois petits points » [onOpenSongMenu] : il ouvre le même menu que le ⋮ de la page
 *    Audio (file, playlist, favoris, partage, infos, MODIFIER LES MÉTADONNÉES) pour la piste en cours.
 *    Caché ([showSongMenu] = false) en mode « entrée externe » (aucun fichier à modifier).
 *
 * → Le bouton ▶/⏸ reste visuellement centré : la ligne 2 est symétrique
 *   (⏮+-10s à gauche, +10s+⏭ à droite, même largeur de chaque côté).
 * → Shuffle et Repeat restent en ligne 1, bien séparés par Queue au centre.
 */
@Composable
fun PlayerControls(
    isPlaying           : Boolean,
    shuffleMode         : ShuffleMode,
    repeatMode          : RepeatMode,
    accentColor         : Color,
    isFavourite         : Boolean,
    onPrevious          : () -> Unit,
    onSkipBackward      : () -> Unit,
    onPlayPause         : () -> Unit,
    onSkipForward       : () -> Unit,
    onNext              : () -> Unit,
    onToggleFavourite   : () -> Unit,
    onToggleShuffle     : () -> Unit,
    onToggleRepeat      : () -> Unit,
    onShowQueue         : () -> Unit,
    modifier            : Modifier = Modifier,
    isSmartShuffleReady : Boolean  = true,
    // NOUVEAU — minuteur d'arrêt : minutes restantes (arrondi au-dessus), null = pas de critère durée.
    sleepTimerMinutes   : Int?     = null,
    // v2 — minuteur d'arrêt : morceaux restant à suivre, null = pas de critère morceaux (les deux null = aucun minuteur).
    sleepTimerSongs     : Int?     = null,
    onOpenSleepTimer    : () -> Unit = {},
    // NOUVEAU — menu ⋮ du morceau en cours (bas droite de l'écran).
    showSongMenu        : Boolean  = true,
    onOpenSongMenu      : () -> Unit = {},
) {
    val activeColor by animateColorAsState(
        targetValue   = accentColor,
        animationSpec = tween(400),
        label         = "AccentColorAnim",
    )
    val inactiveColor = Color.White.copy(alpha = 0.5f)

    Column(modifier = modifier.fillMaxWidth()) {

        // ── Ligne 1 : Queue (gauche) | Shuffle (centre) | Repeat (droite) ──
        Row(
            modifier              = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment     = Alignment.CenterVertically,
        ) {
            // Bouton File de lecture (gauche)
            IconButton(onClick = onShowQueue, modifier = Modifier.tutorialTarget(TutorialTarget.PLAYER_QUEUE)) {
                Icon(
                    imageVector        = Icons.Rounded.QueueMusic,
                    contentDescription = stringResource(R.string.player_queue),
                    tint               = inactiveColor,
                    modifier           = Modifier.size(22.dp),
                )
            }

            // Bouton Shuffle (centre)
            // AJOUT (tutoriels) : le Box ne change pas la mise en page (une seule cellule dans la Row) ; il repère le bouton.
            Box(modifier = Modifier.tutorialTarget(TutorialTarget.PLAYER_SHUFFLE)) {
                ShuffleButton(
                    mode          = shuffleMode,
                    activeColor   = activeColor,
                    inactiveColor = inactiveColor,
                    isSmartReady  = isSmartShuffleReady,
                    onClick       = onToggleShuffle,
                )
            }

            // Bouton Repeat (droite)
            Box(modifier = Modifier.tutorialTarget(TutorialTarget.PLAYER_REPEAT)) {
                RepeatButton(
                    mode          = repeatMode,
                    activeColor   = activeColor,
                    inactiveColor = inactiveColor,
                    onClick       = onToggleRepeat,
                )
            }
        }

        // ── Ligne 2 : ⏮  -10s  ⏸/▶  +10s  ⏭  (tous alignés, centrés) ──
        Row(
            verticalAlignment     = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier              = Modifier.fillMaxWidth().tutorialTarget(TutorialTarget.PLAYER_TRANSPORT),
        ) {
            ControlButton(
                icon               = Icons.Rounded.SkipPrevious,
                contentDescription = stringResource(R.string.player_previous),
                tint               = Color.White,
                size               = 36.dp,
                onClick            = onPrevious,
            )

            ControlButton(
                icon               = Icons.Rounded.Replay10,
                contentDescription = stringResource(R.string.player_rewind_10),
                tint               = Color.White,
                size               = 28.dp,
                onClick            = onSkipBackward,
            )

            PlayPauseButton(
                isPlaying   = isPlaying,
                accentColor = activeColor,
                onClick     = onPlayPause,
            )

            ControlButton(
                icon               = Icons.Rounded.Forward10,
                contentDescription = stringResource(R.string.player_forward_10),
                tint               = Color.White,
                size               = 28.dp,
                onClick            = onSkipForward,
            )

            ControlButton(
                icon               = Icons.Rounded.SkipNext,
                contentDescription = stringResource(R.string.player_next),
                tint               = Color.White,
                size               = 36.dp,
                onClick            = onNext,
            )
        }

        // ── Cœur : SOUS la ligne 2, centré horizontalement ─────────────
        // NOUVEAU — volontairement HORS de la Row ci-dessus : y ajouter le
        // cœur (dans une Column autour de ▶/⏸) rendait cette Column plus
        // haute que les autres boutons, et comme la Row est centrée
        // verticalement sur son enfant le plus haut, ça décalait ▶/⏸ (et
        // tout ce qui l'entoure) vers le haut par rapport à ⏮/-10s/+10s/⏭.
        // En le sortant de la Row, l'alignement des 5 boutons entre eux
        // redevient identique à avant, et le cœur — centré horizontalement
        // dans cette Column parente — tombe naturellement sous ▶/⏸ (la
        // ligne du dessus étant symétrique de part et d'autre du bouton
        // central).
        //
        // NOUVEAU — cette rangée porte aussi le bouton MINUTEUR, à droite (voir point 4 du KDoc).
        // Le ♥ est centré dans un Box pleine largeur (même résultat qu'avant : sous ▶/⏸), et le
        // minuteur est ancré au bord droit. Le retrait de 4 dp est le MÊME que celui de la ligne 1
        // → le minuteur tombe pile sous le bouton Répéter.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .padding(top = 4.dp),
        ) {
            FavouriteButton(
                isFavourite   = isFavourite,
                activeColor   = activeColor,
                inactiveColor = inactiveColor,
                onClick       = onToggleFavourite,
                modifier      = Modifier.align(Alignment.Center).tutorialTarget(TutorialTarget.PLAYER_FAVORITE),
            )
            // Minuteur : à GAUCHE (sous le bouton File de lecture).
            SleepTimerButton(
                remainingMinutes = sleepTimerMinutes,
                songsLeft        = sleepTimerSongs,
                onClick          = onOpenSleepTimer,
                modifier         = Modifier.align(Alignment.CenterStart).tutorialTarget(
                    TutorialTarget.PLAYER_SLEEP),
            )
            // ⋮ : à DROITE (sous le bouton Répéter), à l'ancienne place du minuteur.
            if (showSongMenu) {
                IconButton(
                    onClick  = onOpenSongMenu,
                    modifier = Modifier.align(Alignment.CenterEnd).size(48.dp),
                ) {
                    Icon(
                        imageVector        = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.player_song_actions),
                        tint               = inactiveColor,
                        modifier           = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

// ─── Bouton Favori (♥) ──────────────────────────────────────────────────────

@Composable
private fun FavouriteButton(
    isFavourite  : Boolean,
    activeColor  : Color,
    inactiveColor: Color,
    onClick      : () -> Unit,
    modifier     : Modifier = Modifier,
) {
    IconButton(
        onClick  = onClick,
        modifier = modifier.size(46.dp),
    ) {
        Icon(
            imageVector        = if (isFavourite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = stringResource(if (isFavourite) R.string.player_favorite_remove else R.string.player_favorite_add),
            tint               = if (isFavourite) activeColor else inactiveColor,
            modifier           = Modifier.size(28.dp),
        )
    }
}

// ─── Bouton Shuffle 3 états ───────────────────────────────────────────────────

@Composable
private fun ShuffleButton(
    mode         : ShuffleMode,
    activeColor  : Color,
    inactiveColor: Color,
    isSmartReady : Boolean,
    onClick      : () -> Unit,
) {
    val icon = when (mode) {
        ShuffleMode.SMART -> Icons.Rounded.AutoAwesome
        else              -> Icons.Rounded.Shuffle
    }
    val tint = when (mode) {
        ShuffleMode.OFF   -> inactiveColor
        ShuffleMode.ON    -> activeColor
        ShuffleMode.SMART -> activeColor.copy(alpha = if (isSmartReady) 1f else 0.6f)
    }

    // FIX — le badge ovale ("●"/"AI"/"…") superposé au bas de l'icône a été
    // retiré : seule l'icône (flèches croisées ou étoiles), dont la couleur
    // indique déjà l'état actif/inactif, reste visible.
    IconButton(onClick = onClick) {
        Icon(
            imageVector        = icon,
            contentDescription = stringResource(
                when (mode) {
                    ShuffleMode.OFF   -> R.string.player_shuffle_off
                    ShuffleMode.ON    -> R.string.player_shuffle_on
                    ShuffleMode.SMART -> if (isSmartReady) R.string.player_ai_dj_on else R.string.player_ai_dj_analyzing
                },
            ),
            tint     = tint,
            modifier = Modifier.size(24.dp),
        )
    }
}

// ─── Bouton Repeat ────────────────────────────────────────────────────────────

@Composable
private fun RepeatButton(
    mode         : RepeatMode,
    activeColor  : Color,
    inactiveColor: Color,
    onClick      : () -> Unit,
) {
    ControlButton(
        icon = when (mode) {
            RepeatMode.ONE -> Icons.Rounded.RepeatOne
            else           -> Icons.Rounded.Repeat
        },
        contentDescription = stringResource(
            when (mode) {
                RepeatMode.OFF -> R.string.player_repeat_off
                RepeatMode.ALL -> R.string.player_repeat_all
                RepeatMode.ONE -> R.string.player_repeat_one
            },
        ),
        tint    = if (mode == RepeatMode.OFF) inactiveColor else activeColor,
        size    = 24.dp,
        onClick = onClick,
    )
}

// ─── Helpers ──────────────────────────────────────────────────────────────────

@Composable
private fun ControlButton(
    icon              : ImageVector,
    contentDescription: String,
    tint              : Color,
    size              : Dp,
    onClick           : () -> Unit,
) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector        = icon,
            contentDescription = contentDescription,
            tint               = tint,
            modifier           = Modifier.size(size),
        )
    }
}

@Composable
private fun PlayPauseButton(
    isPlaying  : Boolean,
    accentColor: Color,
    onClick    : () -> Unit,
) {
    FilledIconButton(
        onClick  = onClick,
        colors   = IconButtonDefaults.filledIconButtonColors(
            containerColor = accentColor,
            contentColor   = Color.Black,
        ),
        modifier = Modifier.size(64.dp),
    ) {
        Icon(
            imageVector        = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = stringResource(if (isPlaying) R.string.player_pause else R.string.player_play),
            modifier           = Modifier.size(32.dp),
        )
    }
}