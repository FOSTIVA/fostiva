package com.fostiva.app.share.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.model.ShareUiState
import com.fostiva.app.share.nfc.NfcPreferredService
import com.fostiva.app.share.nfc.NfcStatus
import com.fostiva.app.share.service.ShareSessionManager
import com.fostiva.app.share.ui.components.ManualJoinCard
import com.fostiva.app.share.ui.components.NfcEmitterEffect
import com.fostiva.app.share.ui.components.NfcPulse
import com.fostiva.app.share.ui.components.QrCodeCard
import com.fostiva.app.share.ui.components.ShareCard
import com.fostiva.app.share.ui.components.ShareProgressView
import com.fostiva.app.share.ui.components.ShareResultView
import com.fostiva.app.share.ui.components.ShareSecondaryButton
import com.fostiva.app.share.ui.components.ShareStepper
import com.fostiva.app.share.ui.components.ShareTopBar
import com.fostiva.app.share.ui.components.TransportChips
import com.fostiva.app.share.ui.components.findComponentActivity

/** Écran de l'émetteur : QR + NFC pendant l'attente, puis étapes, progression et résultat. */
@Composable
fun EmitterScreen(state: ShareUiState, manager: ShareSessionManager, onRequestClose: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ShareTopBar(stringResource(if (state.stage.isTerminal) R.string.share_emitter_pair_title_done else R.string.share_emitter_title), onRequestClose)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (state.stage) {
                ShareStage.WAITING_PEER -> WaitingContent(state, manager)
                ShareStage.TRANSFERRING -> {
                    ShareProgressView(state)
                    Spacer(Modifier.height(14.dp))
                    PeerLine(state)
                }
                ShareStage.DONE, ShareStage.FAILED, ShareStage.CANCELLED -> ShareResultView(state, onRequestClose)
                else -> ShareStepper(state)
            }
            if (!state.stage.isTerminal) {
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.share_emitter_keep_open),
                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
        if (!state.stage.isTerminal) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                ShareSecondaryButton(stringResource(R.string.share_emitter_cancel), onRequestClose)
            }
        }
    }
}

@Composable
private fun PeerLine(state: ShareUiState) {
    if (state.peerName.isNotBlank()) {
        Text(stringResource(R.string.share_emitter_sending_to, state.peerName), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WaitingContent(state: ShareUiState, manager: ShareSessionManager) {
    val context = LocalContext.current
    val activity = context.findComponentActivity()
    // Tant que cet écran est visible : service NFC prioritaire + recherche de tags coupée (Android 15+), réappliqués à chaque retour au premier plan.
    NfcEmitterEffect(activity) { manager.logNfc(it) }
    val nfc = remember(state.tokenUrl) { NfcPreferredService.status(context) }

    Text(stringResource(R.string.share_emitter_scan_this_code), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
    Text(
        stringResource(R.string.share_emitter_scan_subtitle), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 16.dp),
    )
    state.tokenUrl?.let { QrCodeCard(it) }
    Spacer(Modifier.height(18.dp))

    ShareCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (nfc == NfcStatus.READY) NfcPulse(size = 72.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(if (nfc == NfcStatus.READY) R.string.share_emitter_or_nfc else R.string.share_emitter_nfc_unavailable),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    when (nfc) {
                        NfcStatus.READY -> stringResource(R.string.share_emitter_nfc_how)
                        NfcStatus.DISABLED -> stringResource(R.string.share_emitter_nfc_disabled)
                        NfcStatus.NO_HCE -> stringResource(R.string.share_emitter_nfc_cannot_emit)
                        NfcStatus.NO_HARDWARE -> stringResource(R.string.share_emitter_nfc_missing)
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (nfc == NfcStatus.DISABLED) {
                    TextButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
                        Text(stringResource(R.string.share_emitter_nfc_enable), color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    ShareCard {
        Text(stringResource(R.string.share_emitter_play_store_note),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(12.dp))
    Text(
        stringResource(R.string.share_emitter_wifi_link, state.transport?.let { stringResource(it.labelRes) } ?: "…"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.Center) {
        TransportChips(selected = state.preferredTransport, onSelect = { manager.switchTransport(it) })
    }
    Spacer(Modifier.height(12.dp))
    if (state.transport == ShareTransport.HOTSPOT && state.homeWifiMhz >= 4900) {
        ShareCard {
            Text(
                stringResource(R.string.share_emitter_5ghz_tip, state.homeWifiMhz),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
    }
    ManualJoinCard(state.linkSsid, state.linkPassphrase, sameWifi = state.transport == ShareTransport.LAN, forReceiver = false)
    state.message?.let { msg ->
        Text(msg.asString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
    }
}