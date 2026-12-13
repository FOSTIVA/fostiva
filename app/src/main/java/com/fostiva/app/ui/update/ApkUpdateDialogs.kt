package com.fostiva.app.ui.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.util.ApkInspectResult
import com.fostiva.app.util.AppVersion

/**
 * Fostiva — Boîtes de dialogue du résultat de la vérification d'un fichier de mise à jour.
 *
 * RÉÉCRIT. Posées par l'écran des Préférences (donc dans le thème de l'app : plus de thème propre ni d'explication
 * d'autorisation, puisque plus aucune autorisation n'est demandée) :
 *  - fichier valable ([ApkInspectResult.NewerVersion]) : « Une nouvelle version est prête » → [Ouvrir mes fichiers] / [Plus tard] ;
 *  - fichier inutilisable (autre application, pas plus récent, autre signature, illisible) : message clair + [OK].
 * Même vocabulaire visuel que la bannière de rappel ([UpdateReminderBanner]) : pastille ronde à l'accent, coins arrondis.
 */
@Composable
fun ApkUpdateDialogs(
    result: ApkInspectResult?,
    onOpenFiles: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (result) {
        null -> Unit
        is ApkInspectResult.NewerVersion -> UpdateReadyDialog(result, onOpenFiles = onOpenFiles, onLater = onDismiss)
        else -> UpdateProblemDialog(result, onClose = onDismiss)
    }
}

@Composable
private fun UpdateReadyDialog(result: ApkInspectResult.NewerVersion, onOpenFiles: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        shape = RoundedCornerShape(28.dp),
        icon = { AccentBadge(Icons.Rounded.SystemUpdate) },
        title = {
            Text(
                text = stringResource(R.string.update_found_title),
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.update_found_body, result.fileName, result.versionName, AppVersion.NAME),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.size(10.dp))
                Text(
                    text = stringResource(R.string.update_found_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { Button(onClick = onOpenFiles) { Text(stringResource(R.string.update_found_action_open_files)) } },
        dismissButton = { TextButton(onClick = onLater) { Text(stringResource(R.string.update_action_later)) } },
    )
}

@Composable
private fun UpdateProblemDialog(result: ApkInspectResult, onClose: () -> Unit) {
    val message = when (result) {
        is ApkInspectResult.NotFostiva -> stringResource(R.string.update_result_not_fostiva, result.fileName)
        is ApkInspectResult.NotNewer -> stringResource(R.string.update_result_not_newer, result.fileName, result.versionName, AppVersion.NAME)
        is ApkInspectResult.WrongSignature -> stringResource(R.string.update_result_wrong_signature, result.fileName)
        is ApkInspectResult.Unreadable -> stringResource(R.string.update_result_unreadable, result.fileName)
        is ApkInspectResult.NewerVersion -> return   // géré par UpdateReadyDialog
    }
    AlertDialog(
        onDismissRequest = onClose,
        shape = RoundedCornerShape(28.dp),
        icon = { AccentBadge(Icons.Rounded.ErrorOutline) },
        title = {
            Text(
                text = stringResource(R.string.update_result_title_problem),
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = { Text(text = message, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { Button(onClick = onClose) { Text(stringResource(R.string.action_ok)) } },
    )
}

/** Pastille ronde à l'accent (comme celle de la bannière de rappel). */
@Composable
private fun AccentBadge(icon: ImageVector) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(26.dp),
        )
    }
}