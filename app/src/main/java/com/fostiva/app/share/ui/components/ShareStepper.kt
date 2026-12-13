package com.fostiva.app.share.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.share.model.ShareRole
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareUiState

/** Liste d'étapes : coche (faite), roue (en cours), cercle (à venir). Les étapes dépendent du rôle. */
@Composable
fun ShareStepper(state: ShareUiState, modifier: Modifier = Modifier) {
    val steps = if (state.role == ShareRole.EMITTER) EMITTER_STEPS else RECEIVER_STEPS
    val current = currentIndex(state)
    ShareCard(modifier) {
        steps.forEachIndexed { i, label ->
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    when {
                        i < current -> Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                        i == current -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.primary)
                        else -> Box(Modifier.size(18.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
                    }
                }
                Spacer(Modifier.width(14.dp))
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (i == current) FontWeight.Bold else FontWeight.Normal,
                    color = if (i <= current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        state.message?.let { msg ->
            Text(
                msg.asString(), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

private val EMITTER_STEPS = listOf(
    R.string.share_step_emitter_preparing, R.string.share_step_emitter_link_ready, R.string.share_step_emitter_peer_connecting,
    R.string.share_step_secure_exchange, R.string.share_step_emitter_peer_reply, R.string.share_step_transfer,
)
private val RECEIVER_STEPS = listOf(
    R.string.share_step_receiver_wifi, R.string.share_step_receiver_connecting, R.string.share_step_secure_exchange,
    R.string.share_step_acceptance, R.string.share_step_transfer, R.string.share_step_receiver_adding,
)

private fun currentIndex(s: ShareUiState): Int =
    if (s.role == ShareRole.EMITTER) when (s.stage) {
        ShareStage.PREPARING -> 0
        ShareStage.WAITING_PEER -> 2
        ShareStage.HANDSHAKE -> 3
        ShareStage.AWAITING_ACCEPT -> 4
        else -> 5
    } else when (s.stage) {
        ShareStage.TOKEN_RECEIVED, ShareStage.JOINING_LINK -> 0
        ShareStage.CONNECTING -> 1
        ShareStage.HANDSHAKE -> 2
        ShareStage.AWAITING_ACCEPT -> 3
        ShareStage.TRANSFERRING -> 4
        else -> 5
    }