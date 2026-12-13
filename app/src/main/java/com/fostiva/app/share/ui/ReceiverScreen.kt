package com.fostiva.app.share.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareUiState
import com.fostiva.app.share.service.ShareSessionManager
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.ui.components.AcceptOfferCard
import com.fostiva.app.share.ui.components.ManualJoinCard
import com.fostiva.app.share.ui.components.PrerequisitesCard
import com.fostiva.app.share.ui.components.ShareProgressView
import com.fostiva.app.share.ui.components.ShareResultView
import com.fostiva.app.share.ui.components.ShareSecondaryButton
import com.fostiva.app.share.ui.components.ShareStepper
import com.fostiva.app.share.ui.components.ShareTopBar
import com.fostiva.app.share.ui.components.rememberPrerequisites

/** Écran du récepteur : ouvert automatiquement par le QR/NFC. Prérequis → connexion → offre → transfert → résultat. */
@Composable
fun ReceiverScreen(state: ShareUiState, manager: ShareSessionManager, onRequestClose: () -> Unit) {
    val prerequisites = rememberPrerequisites()
    // Dès que permission / Wi-Fi sont en place, la connexion démarre toute seule (aucun clic en plus).
    LaunchedEffect(state.stage, prerequisites.missing.isEmpty()) {
        if (state.stage == ShareStage.TOKEN_RECEIVED && prerequisites.missing.isEmpty()) manager.beginReceive()
    }
    Column(Modifier.fillMaxSize()) {
        ShareTopBar(stringResource(if (state.stage.isTerminal) R.string.share_receiver_title else R.string.share_receiver_screen_title), onRequestClose)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (state.stage) {
                ShareStage.TOKEN_RECEIVED -> {
                    Text(stringResource(R.string.share_receiver_offer), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    PrerequisitesCard(prerequisites)
                    if (prerequisites.missing.isEmpty()) ShareStepper(state)
                }
                ShareStage.AWAITING_ACCEPT -> state.offer?.let {
                    AcceptOfferCard(it, onAccept = { skipSimilar -> manager.decideAcceptance(true, skipSimilar) }, onDecline = { manager.decideAcceptance(false) })
                } ?: ShareStepper(state)
                ShareStage.TRANSFERRING -> {
                    ShareProgressView(state)
                    if (state.peerName.isNotBlank()) {
                        Spacer(Modifier.height(14.dp))
                        Text(stringResource(R.string.share_receiver_receiving_from, state.peerName), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                ShareStage.DONE, ShareStage.FAILED, ShareStage.CANCELLED -> ShareResultView(state, onRequestClose)
                else -> {
                    ShareStepper(state)
                    if (state.manualJoin || state.stage == ShareStage.JOINING_LINK) {
                        Spacer(Modifier.height(12.dp))
                        ManualJoinCard(state.linkSsid, state.linkPassphrase, sameWifi = state.transport == ShareTransport.LAN, forReceiver = true)
                    }
                    if (state.stage == ShareStage.JOINING_LINK) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.share_receiver_wifi_prompt),
                            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (!state.stage.isTerminal && state.stage != ShareStage.AWAITING_ACCEPT) {
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.share_receiver_keep_open),
                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
        if (!state.stage.isTerminal && state.stage != ShareStage.AWAITING_ACCEPT) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                ShareSecondaryButton(stringResource(R.string.action_cancel), onRequestClose)
            }
        }
    }
}