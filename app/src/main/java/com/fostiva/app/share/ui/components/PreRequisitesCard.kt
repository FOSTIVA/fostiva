package com.fostiva.app.share.ui.components

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.fostiva.app.R
import com.fostiva.app.share.link.Requirement
import com.fostiva.app.share.link.SharePrerequisites

/** État des prérequis (permission, Wi-Fi, localisation) + actions pour les satisfaire. Se recalcule au retour dans l'app. */
class PrerequisitesState(
    val missing: List<Requirement>,
    val requestPermission: () -> Unit,
    val openWifi: () -> Unit,
    val openLocation: () -> Unit,
    val openAppSettings: () -> Unit,
)

@Composable
fun rememberPrerequisites(): PrerequisitesState {
    val context = LocalContext.current
    val activity = context.findComponentActivity()
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) tick++ }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val missing = remember(tick) { SharePrerequisites.missing(context) }
    fun start(intent: Intent) { runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    return PrerequisitesState(
        missing = missing,
        requestPermission = { launcher.launch(SharePrerequisites.missingPermissions(context).toTypedArray()) },
        openWifi = { start(Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS)) },
        openLocation = { start(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
        openAppSettings = { start(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) },
    )
}

/** Carte listant ce qu'il reste à activer, avec un bouton par action. Invisible si tout est prêt. */
@Composable
fun PrerequisitesCard(state: PrerequisitesState, modifier: Modifier = Modifier) {
    if (state.missing.isEmpty()) return
    ShareCard(modifier) {
        Text(stringResource(R.string.share_prereq_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        state.missing.forEach { requirement ->
            val (text, action, label) = when (requirement) {
                Requirement.PERMISSION -> Triple(
                    stringResource(R.string.share_prereq_permissions),
                    state.requestPermission, stringResource(R.string.share_prereq_allow),
                )
                Requirement.WIFI_OFF -> Triple(stringResource(R.string.share_prereq_wifi_on), state.openWifi, stringResource(R.string.share_prereq_turn_on))
                Requirement.LOCATION_OFF -> Triple(stringResource(R.string.share_prereq_location_on), state.openLocation, stringResource(R.string.share_prereq_turn_on))
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Button(
                    onClick = action, shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
                ) { Text(label, fontWeight = FontWeight.Bold) }
            }
        }
        if (Requirement.PERMISSION in state.missing) {
            TextButton(onClick = state.openAppSettings) {
                Text(stringResource(R.string.share_prereq_open_app_settings), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}