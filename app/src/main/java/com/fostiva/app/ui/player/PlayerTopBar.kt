package com.fostiva.app.ui.player

import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.ui.tutorial.TutorialTarget
import com.fostiva.app.ui.tutorial.tutorialTarget
import com.fostiva.app.externaltools.ExternalTools
import com.fostiva.app.ui.theme.NeutralDark800
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.fostiva.app.R
import com.fostiva.app.share.ui.components.ShareTransferIcon
import com.fostiva.app.viewmodel.PlayerUiViewModel
import androidx.compose.runtime.collectAsState
import androidx.hilt.navigation.compose.hiltViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Fostiva — Barre d'actions du haut de l'écran Lecture.
 *
 * ════════════════════════════════════════════════════════════════════
 * ORDRE DES BOUTONS (voir discussion), de gauche à droite :
 * ════════════════════════════════════════════════════════════════════
 *
 *   [Notube]  [Transfert]  ·········(espace)·········  [Statistiques]  [Enceintes]
 *    └──── groupe gauche ────┘                          └───── groupe droite ─────┘
 *
 * (avant : Transfert + Statistiques collés à gauche via un décalage de 48 dp écrit « en dur »,
 * Enceintes à droite.)
 *
 * SYMÉTRIE / DYNAMISME : deux groupes de MÊME composition (2 boutons de même taille chacun),
 * séparés par un Spacer(weight = 1f). Aucune largeur ni décalage en dur : quelle que soit la
 * largeur de l'écran, les groupes sont plaqués aux deux bords, l'espace central absorbe tout le
 * reste, et la barre reste visuellement équilibrée.
 *
 * BOUTON NOTUBE : seul élément de l'app qui sort du principe hors-ligne. Il dépend de Préférences › Outils externes :
 *  - outils externes DÉSACTIVÉS (défaut) : bouton visible mais grisé ; un tap ouvre [ExternalToolsRequiredDialog] (explication +
 *    bouton vers la page Outils externes des Préférences) et ne redirige JAMAIS vers le site ;
 *  - ACTIVÉS : fonctionnement inchangé, décrit ci-dessous ;
 *  - fonction non compilée dans l'APK ([ExternalTools.IS_AVAILABLE] = false) : bouton non affiché.
 * Un clic (outils activés) n'ouvre PAS le
 * site directement : il affiche d'abord [NotubeDisclaimerDialog] (conditions d'utilisation + case à cocher la première
 * fois, simple rappel ensuite), puis ouvre le navigateur seulement après « Continuer ». L'accord est enregistré sur le
 * téléphone (preuve locale). Tout est tracé dans le log (catégorie UI).
 *
 * @param onOpenTransfer / onOpenStats / onOpenCast  actions existantes, inchangées
 * @param onOpenExternalToolsSettings  ouvre Préférences › Outils externes (bouton de [ExternalToolsRequiredDialog])
 * @param onLog           (tag, message) → fichier de log commun, catégorie UI
 */
@Composable
fun PlayerTopBar(
    accentColor: Color,
    onOpenTransfer: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenCast: () -> Unit,
    onOpenExternalToolsSettings: () -> Unit,
    onLog: (tag: String, message: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // Accord aux conditions du lien Notube (preuve enregistrée sur le téléphone) : même ViewModel que PlayerScreen.
    val uiViewModel: PlayerUiViewModel = hiltViewModel()
    val consentVersion by uiViewModel.notubeConsentVersion.collectAsState()
    val consentAtMs by uiViewModel.notubeConsentAt.collectAsState()
    // Outils externes : activés (consentement daté) ou non. Défaut = non.
    val externalToolsAt by uiViewModel.externalToolsConsentAt.collectAsState()
    val externalToolsEnabled = externalToolsAt > 0L
    val showDownloadButton = ExternalTools.IS_AVAILABLE
    val alreadyAccepted = consentVersion == NotubeLink.TERMS_VERSION
    val locale = context.resources.configuration.locales[0]
    val acceptedOnText = remember(consentAtMs, locale) {
        if (consentAtMs <= 0L) null else runCatching {
            DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
                .format(Instant.ofEpochMilli(consentAtMs).atZone(ZoneId.systemDefault()))
        }.getOrNull()
    }
    val browserErrorText = stringResource(R.string.player_topbar_browser_error)
    var showNotubeDisclaimer by remember { mutableStateOf(false) }
    var showExternalToolsRequired by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        onLog("TopBar", "barre du haut affichée — ordre G→D : [${if (showDownloadButton) "notube, " else ""}transfert_telephones] · espace · [statistiques, enceintes_reseau]")
    }
    LaunchedEffect(showDownloadButton, externalToolsEnabled) {
        onLog(
            "Notube",
            when {
                !showDownloadButton -> "bouton de téléchargement MASQUÉ : outils externes non compilés dans cet APK"
                externalToolsEnabled -> "bouton de téléchargement ACTIF : outils externes activés (consentement daté $externalToolsAt)"
                else -> "bouton de téléchargement GRISÉ : outils externes désactivés → un tap explique comment les activer, aucune redirection"
            },
        )
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth(),
    ) {
        // ── Groupe gauche ────────────────────────────────────────
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (showDownloadButton) {
                TopBarIconButton(
                    icon = NotubeDownloadIcon,
                    description = stringResource(
                        if (externalToolsEnabled) R.string.player_topbar_download else R.string.player_topbar_download_disabled,
                    ),
                    // Grisé quand les outils externes sont désactivés (le bouton reste visible et touchable).
                    dimmed = !externalToolsEnabled,
                    onClick = {
                        if (externalToolsEnabled) {
                            onLog("Notube", "bouton touché → affichage des conditions (accord déjà donné pour la version actuelle : $alreadyAccepted)")
                            showNotubeDisclaimer = true
                        } else {
                            onLog("Notube", "bouton touché alors que les outils externes sont désactivés → note d'information, AUCUNE redirection vers le site")
                            showExternalToolsRequired = true
                        }
                    },
                )
            }
            TopBarIconButton(
                icon = ShareTransferIcon,
                modifier = Modifier.tutorialTarget(TutorialTarget.TOPBAR_SHARE),
                description = stringResource(R.string.player_topbar_share),
                onClick = {
                    onLog("TopBar", "bouton transfert entre téléphones touché")
                    onOpenTransfer()
                },
            )
        }

        // ── Espace central : absorbe toute la largeur restante ────
        Spacer(modifier = Modifier.weight(1f))

        // ── Groupe droite ────────────────────────────────────────
        Row(verticalAlignment = Alignment.CenterVertically) {
            TopBarIconButton(
                icon = Icons.Rounded.BarChart,
                modifier = Modifier.tutorialTarget(TutorialTarget.TOPBAR_STATS),
                description = stringResource(R.string.player_topbar_stats),
                onClick = {
                    onLog("TopBar", "bouton statistiques touché")
                    onOpenStats()
                },
            )
            TopBarIconButton(
                icon = Icons.Rounded.Speaker,
                modifier = Modifier.tutorialTarget(TutorialTarget.TOPBAR_SPEAKERS),
                description = stringResource(R.string.player_topbar_speakers),
                onClick = {
                    onLog("TopBar", "bouton enceintes réseau touché")
                    onOpenCast()
                },
            )
        }
    }

    if (showExternalToolsRequired) {
        ExternalToolsRequiredDialog(
            accentColor = accentColor,
            onOpenSettings = {
                showExternalToolsRequired = false
                onLog("Notube", "« Ouvrir les préférences » touché → Préférences › Outils externes")
                onOpenExternalToolsSettings()
            },
            onDismiss = {
                onLog("Notube", "note « outils externes requis » fermée sans ouvrir les préférences")
                showExternalToolsRequired = false
            },
        )
    }

    if (showNotubeDisclaimer) {
        NotubeDisclaimerDialog(
            accentColor = accentColor,
            alreadyAccepted = alreadyAccepted,
            acceptedOnText = acceptedOnText,
            onDismiss = {
                onLog("Notube", "disclaimer fermé sans continuer (annuler / tap extérieur / retour)")
                showNotubeDisclaimer = false
            },
            onConfirm = { newlyAccepted ->
                showNotubeDisclaimer = false
                if (newlyAccepted) uiViewModel.acceptNotubeTerms()
                onLog("Notube", "« Continuer » touché → ouverture du navigateur (${ExternalTools.host})")
                if (NotubeLink.open(context)) {
                    onLog("Notube", "navigateur lancé — l'utilisateur quitte Fostiva (adresse sans paramètre de suivi)")
                } else {
                    onLog("Notube", "ÉCHEC de l'ouverture du navigateur (aucun navigateur disponible ou fonction non compilée)")
                    Toast.makeText(context, browserErrorText, Toast.LENGTH_LONG).show()
                }
            },
        )
    }
}

/** Bouton icône de la barre du haut : taille IconButton standard (48 dp), même teinte discrète pour tous. */
@Composable
private fun TopBarIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    dimmed: Boolean = false,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = Color.White.copy(alpha = if (dimmed) 0.38f else 0.8f),
        )
    }
}

/**
 * Note affichée quand on touche le bouton de téléchargement alors que les outils externes sont désactivés : explique ce qu'il
 * faut faire et propose d'aller directement dans Préférences › Outils externes. Même style que [NotubeDisclaimerDialog].
 */
@Composable
private fun ExternalToolsRequiredDialog(
    accentColor: Color,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = NeutralDark800,
        shape = RoundedCornerShape(24.dp),
        iconContentColor = accentColor,
        titleContentColor = Color.White,
        textContentColor = Color.White.copy(alpha = 0.8f),
        icon = { Icon(imageVector = NotubeDownloadIcon, contentDescription = null, modifier = Modifier.size(28.dp)) },
        title = {
            Text(
                text = stringResource(R.string.player_external_tools_required_title),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.player_external_tools_required_message),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), color = Color.White.copy(alpha = 0.7f))
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.player_external_tools_required_open),
                    color = accentColor,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        },
    )
}