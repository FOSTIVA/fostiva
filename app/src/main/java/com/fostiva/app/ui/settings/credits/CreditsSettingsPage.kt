package com.fostiva.app.ui.settings.credits

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.ui.settings.SettingsDivider
import com.fostiva.app.ui.settings.SettingsHint
import com.fostiva.app.ui.settings.SettingsInfoRow
import com.fostiva.app.ui.settings.SettingsPage
import com.fostiva.app.ui.settings.SettingsPill
import com.fostiva.app.ui.settings.SettingsSectionHeader
import com.fostiva.app.ui.settings.SettingsSubPageScaffold
import com.fostiva.app.util.AppVersion
import com.fostiva.app.util.LegalIdentity
import com.fostiva.app.viewmodel.SettingsViewModel

/**
 * Fostiva — Préférences › Crédits et licences.
 *
 * NOUVEAU FICHIER — affiche [CreditsContent] avec les composants communs des préférences (mêmes surfaces, mêmes marges de
 * 20 dp, même accent) : fiches sur fond [surfaceVariant] aux coins arrondis, pastilles de licence, lignes « libellé — valeur ».
 * Le texte est SÉLECTIONNABLE et copiable. Chaque ouverture de lien (navigateur) et chaque ouverture de la page sont écrites
 * dans le fichier de log commun (catégorie SETTINGS). Une phrase en bas invite à écrire à [LegalIdentity.CONTACT_EMAIL].
 *
 * MODIFIÉ (licence CC BY-NC-SA des modèles du MTG) : une fiche peut porter une phrase d'attribution imposée et des mentions
 * complémentaires ([CreditLine]) dont les ADRESSES sont cliquables ([CreditLinkedText]) ; chaque ouverture d'adresse est journalisée
 * et la composition du bloc MTG l'est aussi (preuve, dans le fichier de logs, que la mention légale était bien affichée).
 */
@Composable
fun CreditsSettingsPage(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val browserError = stringResource(R.string.credits_browser_error)
    val noEmail = stringResource(R.string.settings_about_no_email)

    LaunchedEffect(Unit) {
        viewModel.logAction("Crédits", "Page Crédits et licences ouverte.")
        CreditsContent.sections.flatMap { it.blocks }.filterIsInstance<CreditBlock.Card>().filter { it.attribution != null }.forEach { card ->
            viewModel.logAction(
                "Crédits",
                "Fiche à attribution imposée affichée : licence=${card.license}, ${card.lines.size} mention(s) complémentaire(s), " +
                        "adresses cliquables=${(listOfNotNull(card.attribution) + card.lines).filter { it.linkArgs }.flatMap { it.args }}",
            )
        }
    }

    fun openUrl(url: String) {
        viewModel.logAction("Crédits", "Ouverture du lien dans le navigateur : $url")
        val error = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.exceptionOrNull()
        if (error != null) {
            viewModel.logAction("Crédits", "ÉCHEC d'ouverture du navigateur : ${error.javaClass.simpleName}: ${error.message}")
            Toast.makeText(context, browserError, Toast.LENGTH_LONG).show()
        }
    }

    SettingsSubPageScaffold(title = stringResource(SettingsPage.CREDITS.titleRes), onBack = onBack) {
        SelectionContainer {
            Column(Modifier.fillMaxWidth()) {
                SettingsHint(
                    text = stringResource(R.string.credits_intro, AppVersion.NAME),
                    modifier = Modifier.padding(top = 8.dp),
                )

                CreditsContent.sections.forEach { section ->
                    SettingsSectionHeader(stringResource(section.title))
                    section.intro?.let { SettingsHint(stringResource(it)) }
                    section.blocks.forEach { block ->
                        when (block) {
                            is CreditBlock.Person -> SettingsInfoRow(stringResource(block.role), block.name)
                            is CreditBlock.Card -> CreditCard(block, ::openUrl)
                            is CreditBlock.Libraries -> block.items.forEachIndexed { i, lib ->
                                if (i > 0) SettingsDivider()
                                SettingsInfoRow(lib.name, lib.license)
                            }
                        }
                    }
                }

                // ── Pied de page : contact ────────────────────────────────────
                Spacer(Modifier.height(20.dp))
                Text(
                    text = stringResource(R.string.credits_footer, LegalIdentity.CONTACT_EMAIL),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                TextButton(
                    onClick = {
                        viewModel.logAction("Crédits", "Contact : ouverture du client e-mail (${LegalIdentity.CONTACT_EMAIL}).")
                        val intent = Intent(Intent.ACTION_SENDTO).apply {
                            data = Uri.parse("mailto:${LegalIdentity.CONTACT_EMAIL}")
                            putExtra(Intent.EXTRA_SUBJECT, "Fostiva ${AppVersion.NAME}")
                        }
                        runCatching { context.startActivity(intent) }.onFailure {
                            viewModel.logAction("Crédits", "Aucun client e-mail disponible : ${it.message}")
                            Toast.makeText(context, noEmail, Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.padding(horizontal = 12.dp),
                ) { Text(LegalIdentity.CONTACT_EMAIL) }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** Fiche « titre + licence + texte + liste + liens » : mêmes fond et coins que les encadrés des préférences. */
@Composable
private fun CreditCard(card: CreditBlock.Card, onOpenUrl: (String) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(card.title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                card.license?.let {
                    Spacer(Modifier.width(8.dp))
                    SettingsPill(it)
                }
            }
            // Phrase d'attribution imposée (MTG) : reprise telle quelle, adresses cliquables.
            card.attribution?.let { line ->
                CreditLinkedText(line, onOpenUrl, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurface)
            }
            // Mentions complémentaires (traduites), une puce chacune.
            card.lines.forEach { line ->
                Row {
                    Text("•", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(16.dp))
                    CreditLinkedText(line, onOpenUrl, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                text = stringResource(card.body, *card.bodyArgs.toTypedArray()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            card.bullets.forEach { item ->
                Row {
                    Text("•", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(16.dp))
                    Text(
                        text = item,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = if (item.contains(' ')) null else FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            card.links.forEach { link ->
                TextButton(onClick = { onOpenUrl(link.url) }) { Text(stringResource(link.label)) }
            }
        }
    }
}

/**
 * Texte d'une ligne de crédit : les adresses de [CreditLine.args] (si [CreditLine.linkArgs]) sont soulignées, colorées avec
 * l'accent des préférences et ouvrent le navigateur au toucher. Sans adresse : simple texte (sélectionnable).
 */
@Composable
private fun CreditLinkedText(line: CreditLine, onOpenUrl: (String) -> Unit, style: TextStyle, color: Color) {
    val text = stringResource(line.res, *line.args.toTypedArray())
    if (!line.linkArgs) {
        Text(text = text, style = style, color = color)
        return
    }
    val linkColor = MaterialTheme.colorScheme.primary
    val annotated = remember(text, line.args, linkColor) {
        buildAnnotatedString {
            append(text)
            line.args.forEach { url ->
                var from = text.indexOf(url)
                while (from >= 0) {
                    val to = from + url.length
                    addStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline), from, to)
                    addStringAnnotation(URL_TAG, url, from, to)
                    from = text.indexOf(url, to)
                }
            }
        }
    }
    ClickableText(
        text = annotated,
        style = style.copy(color = color),
        onClick = { offset -> annotated.getStringAnnotations(URL_TAG, offset, offset).firstOrNull()?.let { onOpenUrl(it.item) } },
    )
}

private const val URL_TAG = "URL"