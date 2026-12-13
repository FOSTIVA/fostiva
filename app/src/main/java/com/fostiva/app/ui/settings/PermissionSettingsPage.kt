package com.fostiva.app.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fostiva.app.R
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.util.PermissionHelper
import com.fostiva.app.viewmodel.SettingsViewModel

/**
 * Fostiva — Préférences › Autorisations (sous-page qui regroupe TOUTES les autorisations).
 *
 * Une ligne par autorisation, avec son état et un bouton « Accorder » tant qu'elle manque :
 *  - fichiers audio (READ_MEDIA_AUDIO / READ_EXTERNAL_STORAGE selon la version d'Android) ;
 *  - notifications (Android 13+) ;
 *  - appareils à proximité / localisation, pour découvrir les enceintes Sonos et DLNA ;
 *  - exemption d'optimisation de batterie (évite que le système coupe la lecture ou l'analyse en arrière-plan).
 *
 * CORRECTIFS : l'état Wi-Fi est maintenant calculé sur la MÊME permission que celle demandée (voir
 * PermissionHelper.hasWifiPermission) et son libellé reflète la vraie permission selon la version d'Android ;
 * un lien vers les réglages système sert quand Android ne réaffiche plus la fenêtre (refus répétés).
 *
 * CORRECTIF D'ORIGINE (exemption batterie — voir discussion « beaucoup de fichiers de logs comme si chaque
 * entrée dans l'app était un redémarrage complet ») : sur de nombreux téléphones (Samsung, Xiaomi, OnePlus,
 * Huawei…), une gestion de batterie agressive peut tuer le service de lecture en arrière-plan MÊME avec un
 * service foreground correctement déclaré — c'est un réglage système propre au fabricant. Demander
 * l'exemption est la dernière ligne de défense recommandée par Android pour les apps de lecture audio.
 */
@Composable
fun PermissionsSettingsPage(
    onBack: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestWifiPermission: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Rafraîchir à chaque retour sur la page (retour d'une fenêtre système ou des réglages Android)
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.refreshPermissions() }
    }

    val status by viewModel.permissionStatus.collectAsState()

    var batteryOptimizationIgnored by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryOptimizationIgnored = isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    SettingsSubPageScaffold(title = stringResource(SettingsPage.PERMISSIONS.titleRes), onBack = onBack) {

        SettingsSectionHeader(stringResource(R.string.settings_permissions_required))
        PermissionRow(
            icon = Icons.Rounded.Lock,
            title = stringResource(R.string.settings_permissions_audio_title),
            technicalName = PermissionHelper.AUDIO_PERMISSION.substringAfterLast('.'),
            description = stringResource(R.string.settings_permissions_audio_desc),
            isGranted = status.storage,
            onRequest = {
                viewModel.logPermissionRequest("fichiers audio")
                onRequestAudioPermission()
            },
        )

        SettingsSectionHeader(stringResource(R.string.settings_permissions_optional))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionRow(
                icon = Icons.Rounded.Notifications,
                title = stringResource(R.string.settings_permissions_notifications_title),
                technicalName = "POST_NOTIFICATIONS",
                description = stringResource(R.string.settings_permissions_notifications_desc),
                isGranted = status.notifications,
                onRequest = {
                    viewModel.logPermissionRequest("notifications")
                    onRequestNotificationPermission()
                },
            )
        }
        PermissionRow(
            icon = Icons.Rounded.Wifi,
            title = stringResource(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) R.string.settings_permissions_nearby_title else R.string.settings_permissions_nearby_title_legacy),
            technicalName = PermissionHelper.WIFI_PERMISSION.substringAfterLast('.'),
            description = stringResource(R.string.settings_permissions_nearby_desc),
            isGranted = status.localNetwork,
            onRequest = {
                viewModel.logPermissionRequest("appareils à proximité / réseau")
                onRequestWifiPermission()
            },
        )
        PermissionRow(
            icon = Icons.Rounded.BatteryChargingFull,
            title = stringResource(R.string.settings_permissions_battery_title),
            technicalName = "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            description = stringResource(R.string.settings_permissions_battery_desc),
            isGranted = batteryOptimizationIgnored,
            onRequest = {
                viewModel.logPermissionRequest("exemption d'optimisation de batterie")
                requestIgnoreBatteryOptimizations(context)
            },
        )

        SettingsDivider()

        SettingsSectionHeader(stringResource(R.string.settings_permissions_system_section))
        SettingsHint(stringResource(R.string.settings_permissions_system_desc))
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                viewModel.logPermissionRequest("ouverture des réglages système de l'application")
                runCatching { context.startActivity(PermissionHelper.openAppSettingsIntent(context)) }
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            Text(stringResource(R.string.settings_permissions_open_settings))
        }
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestIgnoreBatteryOptimizations(context: Context) {
    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    runCatching { context.startActivity(intent) }
}

// ─── Ligne d'autorisation ─────────────────────────────────────────────────────

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    technicalName: String,
    description: String,
    isGranted: Boolean,
    onRequest: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )

        Spacer(Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = technicalName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
        }

        Spacer(Modifier.width(12.dp))

        if (isGranted) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = stringResource(R.string.settings_permissions_granted),
                tint = BrandPrimary,
                modifier = Modifier.size(22.dp),
            )
        } else {
            Button(
                onClick = onRequest,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(stringResource(R.string.action_grant), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}