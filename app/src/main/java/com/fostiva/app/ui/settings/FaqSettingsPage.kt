package com.fostiva.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.ui.settings.faq.FaqContent
import com.fostiva.app.ui.settings.faq.FaqItem
import com.fostiva.app.viewmodel.SettingsViewModel
import kotlinx.coroutines.delay

/** Étiquette des lignes de journal de cette page (catégorie SETTINGS, fichier de logs commun). */
private const val FAQ_LOG_TAG = "FAQ"

/** Délai sans frappe avant d'écrire la recherche dans le journal (évite une ligne par lettre). */
private const val FAQ_SEARCH_LOG_DELAY_MS = 700L

/**
 * Fostiva — Préférences › FAQ : questions fréquentes.
 *
 * Principe : la liste des questions vit dans [FaqContent] (données + priorité) et leurs textes dans strings_faq.xml (une
 * langue par dossier). Cette page ne fait QUE l'affichage :
 *  - une barre de recherche ÉPINGLÉE en haut (elle ne défile pas) : filtre en direct sur la question ET la réponse ;
 *  - une ligne par question : petite flèche au début de la ligne (à gauche en LTR, à droite en arabe) ; un appui déroule
 *    la réponse, un second appui la replie. Plusieurs réponses peuvent rester ouvertes ;
 *  - aucune barre de défilement visible : la page défile simplement.
 * Les textes sont résolus UNE fois par langue (et recalculés si la langue change).
 *
 * Journal : ouverture (nombre de questions, langue, ordre des priorités), chaque dépli / repli, chaque recherche
 * (texte, nombre de résultats, identifiants) et chaque effacement de la recherche.
 */
@Composable
fun FaqSettingsPage(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val items = remember(configuration) { FaqContent.resolve(context.resources) }

    var query by rememberSaveable { mutableStateOf("") }
    // Identifiants des questions dépliées (conservés à la rotation de l'écran).
    var expandedIds by rememberSaveable { mutableStateOf(emptySet<String>()) }

    val visible = remember(items, query) { FaqContent.filter(items, query) }

    LaunchedEffect(items) {
        val language = configuration.locales.get(0)?.toLanguageTag() ?: "?"
        viewModel.logAction(
            FAQ_LOG_TAG,
            "Page ouverte — ${items.size} question(s), langue=$language, ordre (priorité) : " +
                    items.joinToString(" › ") { "${it.id}(${it.priority})" } +
                    if (FaqContent.duplicateIds.isNotEmpty()) " — ⚠ identifiant(s) en double ignoré(s) : ${FaqContent.duplicateIds.joinToString()}" else "",
        )
    }

    LaunchedEffect(query) {
        if (query.isBlank()) return@LaunchedEffect
        delay(FAQ_SEARCH_LOG_DELAY_MS)
        viewModel.logAction(
            FAQ_LOG_TAG,
            "Recherche « $query » → ${visible.size}/${items.size} question(s)" +
                    if (visible.isNotEmpty()) " : ${visible.joinToString { it.id }}" else " (aucun résultat)",
        )
    }

    val searchField: (@Composable ColumnScope.() -> Unit)? = if (items.isNotEmpty()) {
        {
            FaqSearchField(
                query = query,
                onQueryChange = { query = it },
                onClear = {
                    viewModel.logAction(FAQ_LOG_TAG, "Recherche effacée (texte précédent : « $query »)")
                    query = ""
                },
            )
        }
    } else null

    SettingsSubPageScaffold(
        title = stringResource(SettingsPage.FAQ.titleRes),
        onBack = onBack,
        pinnedContent = searchField,
    ) {
        when {
            items.isEmpty() -> SettingsComingSoon(
                icon = Icons.Rounded.HelpOutline,
                title = stringResource(R.string.coming_soon_title),
                text = stringResource(R.string.settings_faq_coming_soon),
            )

            visible.isEmpty() -> SettingsComingSoon(
                icon = Icons.Rounded.SearchOff,
                title = stringResource(R.string.settings_faq_no_result_title),
                text = stringResource(R.string.settings_faq_no_result_text),
            )

            else -> {
                SettingsSectionHeader(stringResource(R.string.settings_faq_title))
                visible.forEach { item ->
                    key(item.id) {
                        val expanded = item.id in expandedIds
                        FaqRow(
                            item = item,
                            expanded = expanded,
                            onToggle = {
                                expandedIds = if (expanded) expandedIds - item.id else expandedIds + item.id
                                viewModel.logAction(
                                    FAQ_LOG_TAG,
                                    "Question « ${item.id} » (priorité ${item.priority}) ${if (!expanded) "dépliée" else "repliée"} : « ${item.question} »",
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Barre de recherche arrondie, aux couleurs de l'application ; la touche « Rechercher » du clavier ferme le clavier. */
@Composable
private fun FaqSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val container = MaterialTheme.colorScheme.surfaceVariant
    TextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.settings_faq_search_hint)) },
        leadingIcon = {
            Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.audio_search_cd))
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = onClear) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.audio_search_clear_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = container,
            unfocusedContainerColor = container,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            errorIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

/**
 * Une question : carte arrondie (même style que les encadrés des Préférences), petite flèche au début de la ligne qui
 * pivote à l'ouverture, puis la question. La réponse se déroule dessous, alignée sur le texte de la question.
 * La flèche repliée pointe vers la fin de la ligne (droite en LTR, gauche en arabe) ; dépliée, elle pointe vers le bas.
 */
@Composable
private fun FaqRow(
    item: FaqItem,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 0f else if (rtl) 90f else -90f,
        animationSpec = tween(durationMillis = 200),
        label = "faqArrow",
    )
    val shape = RoundedCornerShape(14.dp)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = shape,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier
                .clip(shape)
                .clickable(role = Role.Button, onClick = onToggle)
                .padding(horizontal = 14.dp, vertical = 14.dp)
                .animateContentSize(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(if (expanded) R.string.settings_faq_fold else R.string.settings_faq_unfold),
                    tint = if (expanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(22.dp)
                        .rotate(arrowRotation),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = item.question,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = item.answer,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // 22 dp (flèche) + 12 dp (espace) : la réponse s'aligne sur le début du texte de la question.
                    modifier = Modifier.padding(start = 34.dp, top = 10.dp),
                )
            }
        }
    }
}