package com.fostiva.app.ui.tutorial

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * Fostiva — ÉLÉMENTS RÉELS DE L'APP QUE LES TUTORIELS PEUVENT METTRE EN LUMIÈRE.
 *
 * Principe : un écran déclare « ce bouton est la cible X » avec `Modifier.tutorialTarget(TutorialTarget.X)`. Rien ne s'affiche tant
 * qu'aucun tuto ne le demande : le modificateur se contente de mémoriser la position de l'élément. Quand une étape de tuto cible X,
 * le calque (TutorialHost) assombrit tout l'écran SAUF cet élément, qui reste net et entouré d'un anneau d'accent.
 *
 * ═══ COMMENT CIBLER UN NOUVEAU BOUTON ═══
 *  1. Ajouter une valeur à [TutorialTarget].
 *  2. Poser `.tutorialTarget(TutorialTarget.MA_CIBLE)` sur le composable concerné (dans sa chaîne de Modifier).
 *  3. La référencer dans `targets = listOf(TutorialTarget.MA_CIBLE)` d'une étape du catalogue, avec la page à ouvrir ([TutorialScreen]).
 * Si la cible est absente de l'écran (ex. liste vide, fonction non compilée), l'étape s'affiche quand même, sans mise en lumière,
 * avec les icônes de repli de l'étape.
 */
enum class TutorialTarget {
    // Barre de navigation du bas
    NAV_AUDIO, NAV_PLAYER, NAV_PLAYLISTS, NAV_SETTINGS,
    // Onglet Audio
    AUDIO_SUBTABS, AUDIO_SEARCH, AUDIO_FIRST_SONG,
    // Page Lecture : commandes
    PLAYER_TRANSPORT, PLAYER_SHUFFLE, PLAYER_REPEAT, PLAYER_FAVORITE, PLAYER_QUEUE, PLAYER_SLEEP,
    // Page Lecture : barre du haut
    TOPBAR_SHARE, TOPBAR_STATS, TOPBAR_SPEAKERS,
    // Onglet Listes
    PLAYLISTS_NEW,
    // Page Préférences (lignes de la liste principale)
    SETTINGS_EQUALIZER, SETTINGS_TRANSITIONS, SETTINGS_LIBRARY, SETTINGS_DJ, SETTINGS_APPEARANCE,
}

/** Page à ouvrir dans l'app quand une étape s'affiche (l'app y navigue elle-même, puis revient où l'utilisateur était à la fin du tuto). */
enum class TutorialScreen {
    /** Ne rien changer : l'étape n'est liée à aucun écran (ex. widgets, Android Auto). */
    NONE,
    /** Onglet Audio, sous-page Pistes. */
    AUDIO,
    PLAYER,
    PLAYLISTS,
    /** Racine des Préférences. */
    SETTINGS,
}

/** Registre des positions : mémorise, pour chaque cible, le dernier élément affiché à l'écran (accès depuis le thread principal uniquement). */
object TutorialTargets {

    private class Holder(val requester: BringIntoViewRequester) {
        var coordinates: LayoutCoordinates? = null
    }

    private val holders = HashMap<TutorialTarget, Holder>()

    internal fun register(target: TutorialTarget, requester: BringIntoViewRequester) {
        holders[target] = Holder(requester)
    }

    internal fun unregister(target: TutorialTarget, requester: BringIntoViewRequester) {
        // Ne retire que sa propre entrée : pendant un changement d'onglet, l'ancien et le nouvel élément peuvent coexister un instant.
        if (holders[target]?.requester === requester) holders.remove(target)
    }

    internal fun update(target: TutorialTarget, requester: BringIntoViewRequester, coordinates: LayoutCoordinates) {
        holders[target]?.takeIf { it.requester === requester }?.coordinates = coordinates
    }

    /** Rectangle de la cible dans la fenêtre, ou null si elle n'est pas (ou plus) à l'écran. */
    fun boundsOf(target: TutorialTarget): Rect? {
        val c = holders[target]?.coordinates ?: return null
        if (!c.isAttached) return null
        val r = c.boundsInWindow()
        return if (r.width <= 1f || r.height <= 1f) null else r
    }

    /** Fait défiler le conteneur parent pour que la cible soit entièrement visible (liste des Préférences, etc.). */
    @OptIn(ExperimentalFoundationApi::class)
    suspend fun bringIntoView(target: TutorialTarget) {
        holders[target]?.requester?.bringIntoView()
    }
}

/** Déclare cet élément comme cible de tuto (voir [TutorialTarget]). Sans effet visible tant qu'aucun tuto ne le demande. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tutorialTarget(target: TutorialTarget): Modifier = composed {
    val requester = remember { BringIntoViewRequester() }
    DisposableEffect(target, requester) {
        TutorialTargets.register(target, requester)
        onDispose { TutorialTargets.unregister(target, requester) }
    }
    this
        .bringIntoViewRequester(requester)
        .onGloballyPositioned { TutorialTargets.update(target, requester, it) }
}