package com.fostiva.app.share.ui.hub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.share.service.ShareTexts
import com.fostiva.app.share.ui.ShareOverlayController
import com.fostiva.app.share.ui.components.PrerequisitesCard
import com.fostiva.app.share.ui.components.ShareCard
import com.fostiva.app.share.ui.components.SharePrimaryButton
import com.fostiva.app.share.ui.components.ShareTopBar
import com.fostiva.app.share.ui.components.ShareTransferIcon
import com.fostiva.app.share.ui.components.rememberPrerequisites
import com.fostiva.app.share.web.WebShareKind

/**
 * Pages du hub : choix (lecteur), confirmation d'un partage de titres (+ ses QR codes si le mode « Sans Fostiva » est choisi),
 * partage de l'application (choix, puis QR codes).
 */
internal enum class HubPage { CHOICE, SONGS, SONGS_QR, APP, APP_QR }

/**
 * Accueil du partage.
 *
 * CHANGEMENT — il n'y a plus de choix de portée (bibliothèque, playlist, artiste, album, genre, lettre, manuel) :
 * ces partages se lancent depuis les menus d'actions des onglets. Deux cas :
 *  - ouvert depuis le bouton du lecteur ([ShareOverlayController.Request.offerApp]) : deux choix, « le titre en
 *    cours » ou « l'application Fostiva » ;
 *  - ouvert depuis un menu d'actions : directement l'écran de confirmation (résumé, prérequis, bouton), comme avant.
 */
@Composable
fun ShareHubScreen(request: ShareOverlayController.Request?, onClose: () -> Unit, vm: ShareHubViewModel = hiltViewModel()) {
    LaunchedEffect(request) { request?.let { vm.init(it) } }

    val offerApp = request?.offerApp == true
    val hasSongs = request?.initialIds?.isNotEmpty() == true
    // Page de départ, figée à l'ouverture (la requête devient nulle pendant l'animation de fermeture).
    val firstPage = when {
        !offerApp -> HubPage.SONGS
        hasSongs -> HubPage.CHOICE
        else -> HubPage.APP          // lecteur sans titre (entrée ligne) : seule l'application peut être partagée
    }
    var page by remember { mutableStateOf(firstPage) }

    // Fermeture de l'écran (quelle qu'en soit la cause) : le hotspot et le serveur local sont toujours refermés.
    DisposableEffect(Unit) { onDispose { vm.stopWebShare("fermeture de l'écran de partage") } }

    BackHandler(enabled = page == HubPage.SONGS_QR) { vm.stopWebShare("retour depuis les QR codes des titres"); page = HubPage.SONGS }
    BackHandler(enabled = page == HubPage.APP_QR) { vm.stopWebShare("retour depuis les QR codes"); page = HubPage.APP }
    BackHandler(enabled = page == HubPage.APP && firstPage != HubPage.APP) { page = HubPage.CHOICE }
    BackHandler(enabled = page == HubPage.SONGS && offerApp) { page = HubPage.CHOICE }

    when (page) {
        HubPage.CHOICE -> HubChoice(request, vm, onClose) { page = it }
        HubPage.SONGS -> HubSongs(vm, if (offerApp) null else onClose, onBack = { page = HubPage.CHOICE }, onOpenQr = { page = HubPage.SONGS_QR })
        HubPage.SONGS_QR -> WebShareQrScreen(vm, WebShareKind.SONGS, onBack = { vm.stopWebShare("retour depuis les QR codes des titres"); page = HubPage.SONGS })
        HubPage.APP -> AppShareChoiceScreen(
            vm = vm,
            onBack = if (firstPage == HubPage.APP) null else ({ page = HubPage.CHOICE }),
            onClose = onClose,
            onOpenQr = { page = HubPage.APP_QR },
        )
        HubPage.APP_QR -> WebShareQrScreen(vm, WebShareKind.APP, onBack = { vm.stopWebShare("retour depuis les QR codes"); page = HubPage.APP })
    }
}

/** Écran de choix du lecteur : « le titre en cours » ou « l'application ». */
@Composable
private fun HubChoice(request: ShareOverlayController.Request?, vm: ShareHubViewModel, onClose: () -> Unit, go: (HubPage) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ShareTopBar(stringResource(R.string.share_hub_title), onClose)
        LazyColumn(
            Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.share_hub_what_to_share),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground,
                )
            }
            item {
                ScopeRow(
                    Icons.Rounded.MusicNote,
                    stringResource(R.string.share_hub_option_song),
                    request?.label?.asString().orEmpty(),
                    { vm.logChoice("choix : titre en cours de lecture"); go(HubPage.SONGS) },
                )
            }
            item {
                ScopeRow(
                    Icons.Rounded.Android,
                    stringResource(R.string.share_hub_option_app),
                    stringResource(R.string.share_hub_option_app_desc),
                    { vm.logChoice("choix : partager l'application"); go(HubPage.APP) },
                )
            }
            item { ReceiveCard() }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

/**
 * Confirmation d'un partage de titres : résumé de la sélection, CHOIX DU MODE, prérequis Wi-Fi, bouton de démarrage.
 *  - « Avec Fostiva sur les deux téléphones » : partage habituel (canal chiffré, analyses, vérification des fichiers) ;
 *  - « Sans Fostiva / sans Internet » : hotspot + QR codes, l'autre téléphone télécharge depuis son navigateur.
 */
@Composable
private fun HubSongs(vm: ShareHubViewModel, onClose: (() -> Unit)?, onBack: () -> Unit, onOpenQr: () -> Unit) {
    val prerequisites = rememberPrerequisites()
    val summary = vm.summary
    var withoutFostiva by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        if (onClose != null) ShareTopBar(stringResource(R.string.share_hub_title), onClose)
        else ShareTopBar(stringResource(R.string.share_hub_title), onBack, icon = Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
        LazyColumn(
            Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.share_hub_intro),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (summary != null) item {
                ShareCard {
                    Text(stringResource(R.string.share_hub_selection), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(summary.label.asString(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 4.dp))
                    Text(
                        stringResource(R.string.share_hub_selection_summary, quantityString(R.plurals.share_count_tracks, summary.ids.size, summary.ids.size), ShareTexts.formatBytes(LocalContext.current, summary.totalBytes)),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            vm.notice?.let { notice -> item { Text(notice.asString(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) } }
            item {
                Text(
                    stringResource(R.string.share_mode_title),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground,
                )
            }
            item {
                ShareModeCard(
                    selected = !withoutFostiva,
                    title = stringResource(R.string.share_mode_fostiva_title),
                    description = stringResource(R.string.share_mode_fostiva_desc),
                    onClick = { if (withoutFostiva) vm.logChoice("mode de partage : Avec Fostiva sur les deux téléphones"); withoutFostiva = false },
                )
            }
            item {
                ShareModeCard(
                    selected = withoutFostiva,
                    title = stringResource(R.string.share_mode_web_title),
                    description = stringResource(R.string.share_mode_web_desc),
                    onClick = { if (!withoutFostiva) vm.logChoice("mode de partage : Sans Fostiva / sans Internet (navigateur)"); withoutFostiva = true },
                )
            }
            // Transparence : ce que ce mode ne fait PAS (pas de chiffrement applicatif, pas d'analyses, fichiers simples).
            if (withoutFostiva) item {
                ShareCard {
                    Text(stringResource(R.string.share_mode_web_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item { ReceiveCard() }
            item { Spacer(Modifier.height(8.dp)) }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PrerequisitesCard(prerequisites)
            SharePrimaryButton(
                text = stringResource(R.string.action_share),
                onClick = { if (withoutFostiva) { vm.startSongsWifi(); onOpenQr() } else vm.start() },
                enabled = summary != null && prerequisites.missing.isEmpty(),
                icon = ShareTransferIcon,
            )
        }
    }
}

/** Encart « Tu veux recevoir de la musique ? » (inchangé). */
@Composable
internal fun ReceiveCard() {
    ShareCard {
        Text(stringResource(R.string.share_hub_receive_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        Text(
            stringResource(R.string.share_hub_receive_text_v2),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
        )
    }
}