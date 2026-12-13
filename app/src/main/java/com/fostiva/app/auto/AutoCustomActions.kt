package com.fostiva.app.auto

import android.content.Context
import android.os.Bundle
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.R
import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.i18n.LocaleManager
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Fostiva — Android Auto : BOUTONS PERSONNALISÉS de l'écran de lecture de la voiture.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * Trois boutons, dans l'ordre de la page Lecture du téléphone :
 *   1. MODE D'ÉCOUTE — Linéaire → DJ IA → Aléatoire → Linéaire (même cycle que le bouton du téléphone) ;
 *   2. RÉPÉTITION — Aucune → Toute la file → Un morceau → Aucune ;
 *   3. FAVORI — ajoute / retire le morceau en cours des favoris.
 * Précédent / Suivant sont les boutons standard de la voiture (le lecteur de session les gère, voir QueueAwarePlayer).
 * L'icône de chaque bouton reflète l'état courant ; la liste est republiée à chaque changement ([startAutoLayoutObserver]).
 * Les icônes (ic_auto_*) sont des vecteurs MONOCHROMES à couleur fixe : la voiture les teinte elle-même et ne peut pas lire
 * les attributs de thème de l'application.
 */
@UnstableApi
internal object AutoCustomActions {
    const val ACTION_MODE = "com.fostiva.app.auto.MODE"
    const val ACTION_REPEAT = "com.fostiva.app.auto.REPEAT"
    const val ACTION_FAVORITE = "com.fostiva.app.auto.FAVORITE"

    val CMD_MODE = SessionCommand(ACTION_MODE, Bundle.EMPTY)
    val CMD_REPEAT = SessionCommand(ACTION_REPEAT, Bundle.EMPTY)
    val CMD_FAVORITE = SessionCommand(ACTION_FAVORITE, Bundle.EMPTY)

    private fun button(cmd: SessionCommand, name: String, iconRes: Int): CommandButton =
        CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setSessionCommand(cmd).setDisplayName(name).setCustomIconResId(iconRes).build()

    fun buildLayout(context: Context, mode: ShuffleMode, repeat: RepeatMode, favorite: Boolean): List<CommandButton> {
        val c = LocaleManager.wrap(context)
        val modeBtn = when (mode) {
            ShuffleMode.OFF -> button(CMD_MODE, c.getString(R.string.auto_action_mode_linear), R.drawable.ic_auto_mode_linear)
            ShuffleMode.SMART -> button(CMD_MODE, c.getString(R.string.auto_action_mode_dj), R.drawable.ic_auto_mode_dj)
            ShuffleMode.ON -> button(CMD_MODE, c.getString(R.string.auto_action_mode_shuffle), R.drawable.ic_auto_mode_shuffle)
        }
        val repeatBtn = when (repeat) {
            RepeatMode.OFF -> button(CMD_REPEAT, c.getString(R.string.auto_action_repeat_off), R.drawable.ic_auto_repeat_off)
            RepeatMode.ALL -> button(CMD_REPEAT, c.getString(R.string.auto_action_repeat_all), R.drawable.ic_auto_repeat_all)
            RepeatMode.ONE -> button(CMD_REPEAT, c.getString(R.string.auto_action_repeat_one), R.drawable.ic_auto_repeat_one)
        }
        val favBtn = if (favorite) button(CMD_FAVORITE, c.getString(R.string.auto_action_favorite_remove), R.drawable.ic_auto_favorite_on)
        else button(CMD_FAVORITE, c.getString(R.string.auto_action_favorite_add), R.drawable.ic_auto_favorite_off)
        return listOf(modeBtn, repeatBtn, favBtn)
    }

    fun nextMode(m: ShuffleMode) = when (m) { ShuffleMode.OFF -> ShuffleMode.SMART; ShuffleMode.SMART -> ShuffleMode.ON; ShuffleMode.ON -> ShuffleMode.OFF }
    fun nextRepeat(r: RepeatMode) = when (r) { RepeatMode.OFF -> RepeatMode.ALL; RepeatMode.ALL -> RepeatMode.ONE; RepeatMode.ONE -> RepeatMode.OFF }
}

/**
 * Observe mode d'écoute, répétition et favori du morceau courant, et republie la disposition des boutons de la session
 * (donc l'écran de la voiture) à chaque changement. À lancer une fois la session créée (FostivaMediaService.onCreate).
 */
@UnstableApi
internal fun FostivaMediaService.startAutoLayoutObserver() {
    val service = this
    val repeatFlow = FostivaMediaService.playbackState.map { st ->
        when (st) {
            is PlaybackState.Playing -> st.repeatMode
            is PlaybackState.Paused -> st.repeatMode
            else -> queueManager.currentRepeatMode
        }
    }
    val favFlow = combine(
        FostivaMediaService.playbackState.map { it.currentSong?.id }.distinctUntilChanged(),
        songRepository.observeFavorites().map { favs -> favs.map { it.id }.toSet() },
    ) { id, favs -> id != null && id in favs }

    mainScope.launch {
        combine(FostivaMediaService.listenMode, repeatFlow, favFlow) { m, r, f -> Triple(m, r, f) }
            .distinctUntilChanged()
            .collect { (m, r, f) ->
                runCatching { mediaSession.setCustomLayout(AutoCustomActions.buildLayout(service, m, r, f)) }
                    .onSuccess { autoLog.i("Boutons", "disposition republiée : mode=$m répétition=$r favori=$f") }
                    .onFailure { autoLog.e("Boutons", "republication impossible", it) }
            }
    }
}