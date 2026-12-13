package com.fostiva.app.share.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.share.model.ShareTransport

/** Choix du mode de lien Wi-Fi : Auto (hotspot puis Wi-Fi Direct), ou un mode imposé. Utile si l'un échoue sur un modèle. */
@Composable
fun TransportChips(selected: ShareTransport?, onSelect: (ShareTransport?) -> Unit, modifier: Modifier = Modifier) {
    val colors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedLabelColor = MaterialTheme.colorScheme.primary,
    )
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text(stringResource(R.string.share_transport_auto)) }, colors = colors)
        ShareTransport.entries.forEach { t ->
            FilterChip(selected = selected == t, onClick = { onSelect(t) }, label = { Text(stringResource(t.labelRes)) }, colors = colors)
        }
    }
}