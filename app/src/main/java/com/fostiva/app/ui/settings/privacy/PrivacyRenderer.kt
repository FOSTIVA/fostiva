package com.fostiva.app.ui.settings.privacy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.ui.settings.SettingsHint
import com.fostiva.app.ui.settings.SettingsNavRow
import com.fostiva.app.ui.settings.SettingsNoteCard
import com.fostiva.app.ui.settings.SettingsPill
import com.fostiva.app.util.LegalIdentity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Fostiva — Préférences › Confidentialité : AFFICHAGE d'une rubrique (aucun contenu ici : voir [PrivacyContent]).
 *
 * NOUVEAU FICHIER — réutilise les composants des préférences ([SettingsNoteCard], [SettingsNavRow], [SettingsPill],
 * [SettingsHint]) pour garder exactement le style de l'application. Le texte est SÉLECTIONNABLE et copiable
 * ([SelectionContainer]), les titres sont déclarés comme tels pour les lecteurs d'écran.
 */

/** « Version 1.0 · mise à jour le 11 novembre 2026 » (date dans la langue de l'utilisateur). */
@Composable
internal fun privacyVersionLine(): String =
    stringResource(R.string.privacy_version_line, LegalIdentity.POLICY_VERSION, formatPrivacyDate(LegalIdentity.POLICY_DATE_ISO))

/** Date AAAA-MM-JJ → format long de la langue en cours (retombe sur le texte d'origine si illisible). */
@Composable
internal fun formatPrivacyDate(iso: String): String {
    val locale = LocalContext.current.resources.configuration.locales[0]
    return runCatching { LocalDate.parse(iso).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)) }
        .getOrDefault(iso)
}

/** Texte d'une chaîne avec ses valeurs (durées accordées au pluriel de la langue). */
@Composable
internal fun PrivacyLine.resolve(): String {
    val values: Array<Any> = args.map { arg ->
        when (arg) {
            is PrivacyArg.Text -> arg.value
            is PrivacyArg.Number -> arg.value
            is PrivacyArg.Months -> quantityString(R.plurals.privacy_unit_months, arg.value, arg.value)
            is PrivacyArg.Years -> quantityString(R.plurals.privacy_unit_years, arg.value, arg.value)
        }
    }.toTypedArray()
    return stringResource(res, *values)
}

/** Corps d'une rubrique : la liste des blocs de [PrivacyContent.blocks], dans l'ordre. */
@Composable
internal fun PrivacyTopicBody(blocks: List<PrivacyBlock>, onAction: (PrivacyAction) -> Unit) {
    SelectionContainer {
        Column(Modifier.fillMaxWidth()) {
            SettingsHint(privacyVersionLine(), Modifier.padding(bottom = 4.dp))
            blocks.forEach { block -> PrivacyBlockView(block, onAction) }
        }
    }
}

@Composable
private fun PrivacyBlockView(block: PrivacyBlock, onAction: (PrivacyAction) -> Unit) {
    when (block) {
        is PrivacyBlock.Heading -> SectionTitle(block.line.resolve())
        is PrivacyBlock.ArticleHeading -> SectionTitle(stringResource(R.string.privacy_article_title, block.number, stringResource(block.title)))
        is PrivacyBlock.Paragraph -> Body(block.line.resolve())
        is PrivacyBlock.Bullets -> block.lines.forEach { BulletRow("•", it.resolve()) }
        is PrivacyBlock.Numbered -> block.lines.forEachIndexed { i, line -> BulletRow("${i + 1}.", line.resolve()) }
        is PrivacyBlock.Note -> SettingsNoteCard(text = block.line.resolve())
        is PrivacyBlock.Item -> ItemCard(block.title.resolve(), block.body.resolve())
        is PrivacyBlock.Change -> ChangeRow(block.version, formatPrivacyDate(block.dateIso), block.line.resolve())
        is PrivacyBlock.Action -> SettingsNavRow(
            icon = block.icon,
            title = block.label.resolve(),
            subtitle = "",
            onClick = { onAction(block.action) },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier
            .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

@Composable
private fun Body(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 5.dp),
    )
}

@Composable
private fun BulletRow(marker: String, text: String) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 3.dp, bottom = 3.dp)) {
        Text(marker, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(22.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
    }
}

/** Fiche « titre + explication » : même fond et mêmes coins que les encadrés des préférences. */
@Composable
private fun ItemCard(title: String, body: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChangeRow(version: String, date: String, text: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsPill(version)
            Spacer(Modifier.width(10.dp))
            Text(date, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 6.dp))
    }
}