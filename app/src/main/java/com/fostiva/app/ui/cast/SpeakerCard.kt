package com.fostiva.app.ui.cast

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.data.model.SpeakerProtocol
import com.fostiva.app.ui.theme.BrandPrimary

/**
 * Fostiva — SpeakerCard v2
 *
 * FIX v2 :
 *  - Volume -1 (inconnu, en cours de découverte) → slider à 0 et texte "…"
 *    au lieu d'un slider invisible à -1.
 *  - remember clé sur speaker.id + speaker.volume pour réagir aux mises à jour
 *    du volume réel après la découverte SSDP.
 */
@Composable
fun SpeakerCard(
    speaker       : Speaker,
    isActive      : Boolean,
    onSelect      : () -> Unit,
    onLongPress   : () -> Unit,
    onVolumeChange: (Int) -> Unit,
    isInGroup     : Boolean = false,
    modifier      : Modifier = Modifier,
) {
    // FIX : volume -1 = inconnu (découverte en cours) → on affiche 0 en attendant
    val initialVolume = speaker.volume.coerceAtLeast(0).toFloat()
    var volume by remember(speaker.id, speaker.volume) { mutableFloatStateOf(initialVolume) }
    val volumeUnknown = speaker.volume < 0

    val borderColor     = if (isActive) BrandPrimary else MaterialTheme.colorScheme.outline
    val backgroundColor = if (isActive) BrandPrimary.copy(alpha = 0.08f)
    else MaterialTheme.colorScheme.surfaceVariant

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(backgroundColor)
            .clickable(onClick = onSelect)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Icône protocole
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                Icon(
                    imageVector = when (speaker.protocol) {
                        SpeakerProtocol.SONOS -> Icons.Rounded.SurroundSound
                        SpeakerProtocol.DLNA  -> Icons.Rounded.Speaker
                    },
                    contentDescription = speaker.protocol.name,
                    tint = if (isActive) BrandPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text  = speaker.name,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text  = buildString {
                        append(speaker.protocol.name.replaceFirstChar { it.uppercase() })
                        if (isInGroup) append(stringResource(R.string.cast_in_group_suffix))
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Point vert "actif"
            if (isActive) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(BrandPrimary),
                )
            }
        }

        // Slider volume
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Icon(
                imageVector        = Icons.Rounded.VolumeUp,
                contentDescription = stringResource(R.string.cast_volume_cd),
                modifier           = Modifier.size(16.dp),
                tint               = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value               = volume,
                onValueChange       = { volume = it },
                // FIX : ne pas envoyer de commande si volume inconnu (évite
                //        d'envoyer accidentellement "setVolume(0)" avant la découverte)
                enabled             = !volumeUnknown,
                onValueChangeFinished = {
                    if (!volumeUnknown) onVolumeChange(volume.toInt())
                },
                valueRange = 0f..100f,
                colors     = SliderDefaults.colors(
                    thumbColor       = if (isActive) BrandPrimary
                    else MaterialTheme.colorScheme.primary,
                    activeTrackColor = if (isActive) BrandPrimary
                    else MaterialTheme.colorScheme.primary,
                ),
                modifier = Modifier.weight(1f),
            )
            Text(
                // FIX : afficher "…" si volume inconnu
                text     = if (volumeUnknown) "…" else "${volume.toInt()}",
                style    = MaterialTheme.typography.labelSmall,
                color    = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(28.dp),
            )
        }
    }
}