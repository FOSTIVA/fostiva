package com.fostiva.app.share.ui.hub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.ui.components.PrerequisitesCard
import com.fostiva.app.share.ui.components.QrCodeCard
import com.fostiva.app.share.ui.components.ShareCard
import com.fostiva.app.share.ui.components.SharePrimaryButton
import com.fostiva.app.share.ui.components.ShareSecondaryButton
import com.fostiva.app.share.ui.components.ShareTopBar
import com.fostiva.app.share.ui.components.rememberPrerequisites
import com.fostiva.app.share.web.WebShareKind
import com.fostiva.app.share.web.WebShareStage

/**
 * Fostiva — Partager l'application (deux pages du hub).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — même style que le reste du partage (ShareCard, ScopeRow, boutons pilule, QrCodeCard)
 * ════════════════════════════════════════════════════════════════════
 *  - [AppShareChoiceScreen] : deux façons d'envoyer l'installateur.
 *      A. « Avec une autre application » : feuille de partage Android (Quick Share, Bluetooth, messagerie…).
 *      B. « Sans rien d'installé » : hotspot local + deux QR codes (rejoindre le Wi-Fi, puis télécharger).
 *  - [WebShareQrScreen] : les deux QR codes, une étape à la fois (grands, faciles à scanner). Écran COMMUN à
 *    l'application et au partage de titres « Sans Fostiva » (seuls les textes de l'étape 2 changent, voir [WebShareKind]).
 */

/** Page « comment envoyer l'application ». [onBack] nul = première page du hub (croix de fermeture à la place de la flèche). */
@Composable
internal fun AppShareChoiceScreen(vm: ShareHubViewModel, onBack: (() -> Unit)?, onClose: () -> Unit, onOpenQr: () -> Unit) {
    val context = LocalContext.current
    val prerequisites = rememberPrerequisites()
    val wifiSupported = ShareConfig.isSupported()
    val wifiReady = wifiSupported && prerequisites.missing.isEmpty()

    Column(Modifier.fillMaxSize()) {
        if (onBack != null) ShareTopBar(stringResource(R.string.share_app_title), onBack, icon = Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
        else ShareTopBar(stringResource(R.string.share_app_title), onClose)
        LazyColumn(
            Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.share_app_intro),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                ScopeRow(
                    Icons.Rounded.Share,
                    stringResource(R.string.share_app_via_apps),
                    stringResource(R.string.share_app_via_apps_desc),
                    { vm.shareAppViaApps(context) },
                )
            }
            if (wifiSupported) item {
                ScopeRow(
                    Icons.Rounded.QrCode2,
                    stringResource(R.string.share_app_via_wifi),
                    stringResource(R.string.share_app_via_wifi_desc),
                    { if (wifiReady) { vm.startAppWifi(); onOpenQr() } },
                    modifier = Modifier.alpha(if (wifiReady) 1f else 0.5f),
                )
            }
            vm.appNotice?.let { notice -> item { Text(notice.asString(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) } }
            item {
                ShareCard {
                    Text(stringResource(R.string.share_app_install_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        stringResource(R.string.share_app_install_text),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
        // Les prérequis (permissions, Wi-Fi, localisation) ne concernent que la méthode B.
        if (wifiSupported && prerequisites.missing.isNotEmpty()) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) { PrerequisitesCard(prerequisites) }
        }
    }
}

/** Page des QR codes : étape 1 « rejoindre le Wi-Fi », étape 2 « télécharger Fostiva » ou « télécharger les titres ». */
@Composable
internal fun WebShareQrScreen(vm: ShareHubViewModel, kind: WebShareKind, onBack: () -> Unit) {
    val state by vm.webState.collectAsState()
    val isSongs = kind == WebShareKind.SONGS
    val retry = { if (isSongs) vm.startSongsWifi() else vm.startAppWifi() }
    var step by rememberSaveable { mutableIntStateOf(1) }

    // L'écran reste allumé : le hotspot et le serveur ne servent que tant que Fostiva est au premier plan.
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize()) {
        ShareTopBar(stringResource(if (isSongs) R.string.share_web_qr_title else R.string.share_app_qr_title), onBack, icon = Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
        when (state.stage) {
            WebShareStage.IDLE, WebShareStage.PREPARING -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator(Modifier.size(40.dp), color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.share_app_qr_preparing), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            WebShareStage.FAILED -> Column(Modifier.weight(1f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ShareCard {
                    Text(stringResource(R.string.share_stage_failed), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    state.error?.let {
                        Text(it.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                SharePrimaryButton(stringResource(R.string.share_app_qr_retry), onClick = { step = 1; retry() })
            }

            WebShareStage.READY -> LazyColumn(
                Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item {
                    Text(
                        stringResource(if (step == 1) R.string.share_app_qr_step1_title else if (isSongs) R.string.share_web_qr_step2_title else R.string.share_app_qr_step2_title),
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        if (step == 1) stringResource(R.string.share_app_qr_step1_desc, state.ssid.orEmpty())
                        else stringResource(if (isSongs) R.string.share_web_qr_step2_desc else R.string.share_app_qr_step2_desc),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
                item {
                    val payload = if (step == 1) state.wifiQr else state.url
                    if (payload != null) QrCodeCard(payload, size = 260.dp)
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        if (step == 2) ShareSecondaryButton(stringResource(R.string.share_app_qr_previous), onClick = { step = 1 }, modifier = Modifier.weight(1f))
                        else SharePrimaryButton(stringResource(R.string.share_app_qr_next), onClick = { step = 2 }, modifier = Modifier.weight(1f))
                    }
                }
                if (state.downloadsStarted > 0) item {
                    Text(
                        if (state.itemsCompleted > 0) {
                            if (isSongs) stringResource(R.string.share_web_qr_downloaded, quantityString(R.plurals.share_count_tracks, state.itemsCompleted, state.itemsCompleted))
                            else stringResource(R.string.share_app_qr_downloaded, state.itemsCompleted)
                        } else stringResource(R.string.share_app_qr_downloading),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    ShareCard {
                        Text(stringResource(R.string.share_manual_join_header), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                        Text(stringResource(R.string.share_manual_join_network, state.ssid.orEmpty()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                        Text(stringResource(R.string.share_manual_join_password, state.passphrase.orEmpty()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.share_app_qr_manual_address, state.url.orEmpty()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item {
                    Text(
                        stringResource(R.string.share_app_qr_keep_open),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        if (state.stage == WebShareStage.READY || state.stage == WebShareStage.PREPARING) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                ShareSecondaryButton(stringResource(R.string.share_app_qr_stop), onClick = onBack)
            }
        }
    }
}