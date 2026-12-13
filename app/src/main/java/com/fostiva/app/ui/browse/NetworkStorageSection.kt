package com.fostiva.app.ui.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Section within [BrowseScreen] showing discovered network servers (NAS / UPnP).
 *
 * This section is intentionally minimal in Phase 1 — it lists detected servers
 * from [BrowseViewModel.networkServers] and lets the user browse into them.
 * Actual file streaming is delegated to libVLC directly.
 *
 * Hidden entirely if [servers] is empty (network discovery pending or unavailable).
 *
 * @param servers       Discovered UPnP / SMB servers from [SpeakerDiscoveryService].
 * @param onServerClick Open the server file browser.
 * @param onSongClick   Play a song by ID (after picking a remote file).
 */
@Composable
fun NetworkStorageSection(
    servers: List<NetworkServer>,
    onServerClick: (NetworkServer) -> Unit,
    onSongClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (servers.isEmpty()) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 24.dp, bottom = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        ) {
            Text(
                text = "Réseau local",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "Simplifié v1",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(top = 8.dp),
        ) {
            items(servers, key = { it.address }) { server ->
                NetworkServerChip(server = server, onClick = { onServerClick(server) })
            }
        }
    }
}

// ─── Server chip ──────────────────────────────────────────────────────────────

@Composable
private fun NetworkServerChip(server: NetworkServer, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Icon(
                imageVector = if (server.type == NetworkServerType.NAS) Icons.Rounded.Storage
                else Icons.Rounded.Computer,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Column {
                Text(
                    text = server.displayName,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = server.address,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ─── Models ───────────────────────────────────────────────────────────────────

enum class NetworkServerType { NAS, UPNP }

data class NetworkServer(
    val displayName: String,
    val address: String,
    val type: NetworkServerType,
)
