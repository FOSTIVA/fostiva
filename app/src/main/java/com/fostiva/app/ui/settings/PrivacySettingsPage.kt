package com.fostiva.app.ui.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.ui.settings.privacy.PrivacyAction
import com.fostiva.app.ui.settings.privacy.PrivacyContent
import com.fostiva.app.ui.settings.privacy.PrivacyGroup
import com.fostiva.app.ui.settings.privacy.PrivacyTopic
import com.fostiva.app.ui.settings.privacy.PrivacyTopicBody
import com.fostiva.app.ui.settings.privacy.privacyVersionLine
import com.fostiva.app.viewmodel.SettingsViewModel

/**
 * Fostiva — Préférences › Confidentialité : politique de confidentialité, en deux niveaux.
 *
 * ════════════════════════════════════════════════════════════════════
 * REMPLACE l'ancienne page « bientôt disponible »
 * ════════════════════════════════════════════════════════════════════
 *  - NIVEAU 1 (accueil) : « Fostiva en 5 lignes » puis les rubriques par groupe (L'essentiel · Tes données ·
 *    Tiers et soutien · Aller plus loin), chacune avec son résumé.
 *  - NIVEAU 2 (rubrique) : le texte détaillé ([PrivacyContent]) ; la flèche de retour (barre du haut ET geste/bouton
 *    système) revient à l'accueil, puis quitte la page.
 * Pur affichage, aucun réseau, aucune WebView, rien à accepter : page d'information seulement (jamais montrée au
 * premier lancement). Le contenu s'édite dans ui/settings/privacy/PrivacyContent.kt, les valeurs légales dans
 * util/LegalIdentity.kt, les textes dans res/values* /strings_privacy.xml.
 * Journal : chaque ouverture/fermeture de rubrique et chaque lien externe sont écrits dans le fichier de logs commun.
 */
@Composable
fun PrivacySettingsPage(onBack: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    // Rubrique ouverte (identifiant texte, conservé à la rotation de l'écran) ; null = accueil.
    var topicId by rememberSaveable { mutableStateOf<String?>(null) }
    val topic = PrivacyTopic.fromId(topicId)

    // Le BackHandler global de FostivaApp quitte la page ; celui-ci est plus récent : il ramène d'abord à l'accueil.
    BackHandler(enabled = topic != null) {
        viewModel.logAction("Confidentialité", "retour à l'accueil depuis la rubrique « ${topic?.id} »")
        topicId = null
    }

    fun open(target: PrivacyTopic) {
        viewModel.logAction("Confidentialité", "rubrique ouverte : « ${target.id} »")
        topicId = target.id
    }

    fun perform(action: PrivacyAction) {
        val intent = when (action) {
            is PrivacyAction.Email -> Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${action.address}"))
            is PrivacyAction.Url -> Intent(Intent.ACTION_VIEW, Uri.parse(action.url))
        }
        val what = when (action) {
            is PrivacyAction.Email -> "e-mail vers ${action.address}"
            is PrivacyAction.Url -> "lien ${action.url} (l'utilisateur quitte Fostiva pour son navigateur)"
        }
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onSuccess { viewModel.logAction("Confidentialité", "ouverture : $what") }
            .onFailure {
                viewModel.logAction("Confidentialité", "ouverture impossible : $what — ${it.javaClass.simpleName}")
                Toast.makeText(context, R.string.privacy_link_error, Toast.LENGTH_SHORT).show()
            }
    }

    // key(topicId) : chaque écran repart en haut (le défilement du cadre est recréé).
    key(topicId) {
        SettingsSubPageScaffold(
            title = stringResource(topic?.title ?: SettingsPage.PRIVACY.titleRes),
            onBack = {
                if (topic != null) {
                    viewModel.logAction("Confidentialité", "retour à l'accueil depuis la rubrique « ${topic.id} »")
                    topicId = null
                } else onBack()
            },
        ) {
            if (topic == null) PrivacyHome(onOpen = ::open)
            else PrivacyTopicBody(PrivacyContent.blocks(topic), onAction = ::perform)
        }
    }
}

/** Accueil : en-tête « Fostiva en 5 lignes », rubriques par groupe, version et date. */
@Composable
private fun ColumnScope.PrivacyHome(onOpen: (PrivacyTopic) -> Unit) {
    PrivacyHero()
    PrivacyGroup.values().forEach { group ->
        SettingsSectionHeader(stringResource(group.title))
        PrivacyTopic.values().filter { it.group == group }.forEach { topic ->
            SettingsNavRow(
                icon = topic.icon,
                title = stringResource(topic.title),
                subtitle = stringResource(topic.summary),
                onClick = { onOpen(topic) },
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    SettingsHint(privacyVersionLine())
}

/** Carte d'accueil : bouclier, titre amical et les 5 engagements en une ligne chacun. */
@Composable
private fun PrivacyHero() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Shield, null, tint = MaterialTheme.colorScheme.primary) }
                Spacer(Modifier.width(14.dp))
                Text(
                    stringResource(R.string.privacy_hero_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
            }
            Text(
                stringResource(R.string.privacy_hero_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                PrivacyContent.heroPoints.forEach { res ->
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(res), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}