package com.fostiva.app.share.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.model.ShareRole
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.ui.hub.ShareHubScreen
import com.fostiva.app.ui.audio.LocalUiLog
import com.fostiva.app.ui.background.LocalHasCustomWallpaper
import com.fostiva.app.ui.background.solidBackground

/**
 * Racine des écrans de partage, à placer UNE fois dans FostivaApp (dans le thème de l'app, au-dessus du reste).
 * Choisit l'écran : accueil du partage (demande d'ouverture), émetteur ou récepteur (session en cours).
 * Gère le retour système et la confirmation d'annulation.
 */
@Composable
fun ShareHost() {
    val vm: ShareHostViewModel = hiltViewModel()
    val manager = vm.manager
    val state by manager.state.collectAsState()
    val request by ShareOverlayController.request.collectAsState()
    var confirmCancel by remember { mutableStateOf(false) }

    val sessionActive = state.stage != ShareStage.IDLE
    val visible = sessionActive || request != null

    // Fermeture / retour : dépend de l'étape (rien à confirmer hors transfert actif).
    val requestClose: () -> Unit = {
        when {
            !sessionActive -> ShareOverlayController.close()
            state.stage.isTerminal -> { manager.reset(); ShareOverlayController.close() }
            state.stage == ShareStage.TOKEN_RECEIVED -> manager.cancel(UiText.res(R.string.share_cancelled_declined), "Partage refusé.")
            else -> confirmCancel = true
        }
    }
    BackHandler(enabled = visible) { requestClose() }

    // CORRECTIF « panneau transparent » : avec un fond d'écran personnalisé, colorScheme.background est transparent,
    // et cet overlay plein écran laissait voir les boutons de la page en dessous → fond OPAQUE (solidBackground).
    val uiLog = LocalUiLog.current
    val hasWallpaper = LocalHasCustomWallpaper.current
    LaunchedEffect(visible) {
        uiLog("Partage", "overlay de partage ${if (visible) "affiché" else "masqué"} — fond OPAQUE " +
                "(fond d'écran personnalisé ${if (hasWallpaper) "actif — masqué derrière le panneau" else "absent"})")
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(tween(320)) { it } + fadeIn(tween(220)),
        exit = slideOutVertically(tween(260)) { it } + fadeOut(tween(200)),
    ) {
        Surface(Modifier.fillMaxSize(), color = solidBackground()) {
            Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                when {
                    sessionActive && state.role == ShareRole.EMITTER -> EmitterScreen(state, manager, requestClose)
                    sessionActive -> ReceiverScreen(state, manager, requestClose)
                    else -> ShareHubScreen(request, onClose = { ShareOverlayController.close() })
                }
            }
        }
    }

    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text(stringResource(R.string.share_host_cancel_title)) },
            text = { Text(stringResource(R.string.share_host_cancel_text)) },
            confirmButton = {
                TextButton(onClick = { confirmCancel = false; manager.cancel() }) { Text(stringResource(R.string.share_emitter_cancel), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text(stringResource(R.string.action_continue)) } },
        )
    }
}