package com.fostiva.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.i18n.AppLanguage
import com.fostiva.app.i18n.LocaleManager

/**
 * Fostiva — Écran de choix de la langue, affiché UNE SEULE FOIS, au tout premier démarrage,
 * AVANT toute demande d'autorisation (MainActivity bloque les autorisations tant que rien n'est choisi).
 *
 * Il est volontairement rédigé en ANGLAIS (ressources `res/values/`) : l'utilisateur n'a pas encore
 * choisi sa langue. L'icône de globe rend l'objet du choix évident même sans lire. La langue du
 * téléphone est présélectionnée si l'application la gère ([initial]).
 *
 * Après « Continue », l'appelant enregistre la langue puis recrée l'activité : l'application repart
 * dans la langue choisie et enchaîne sur les autorisations.
 */
@Composable
fun LanguageSelectionScreen(
    initial: AppLanguage,
    onConfirm: (AppLanguage) -> Unit,
) {
    var selected by remember { mutableStateOf(initial) }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 32.dp, vertical = 24.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(104.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Language,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(56.dp),
                    )
                }

                Spacer(Modifier.height(28.dp))
                Text(
                    text = stringResource(R.string.language_picker_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.language_picker_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(32.dp))
                com.fostiva.app.ui.common.LanguageDropdown(
                    selected = selected,
                    label = stringResource(R.string.language_field_label),
                    onSelected = {
                        LocaleManager.info("Écran de choix initial : sélection ${selected.code} → ${it.code} (pas encore validée).")
                        selected = it
                    },
                    onMenuToggled = { open ->
                        LocaleManager.info("Écran de choix initial : menu des langues ${if (open) "ouvert" else "fermé"}.")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(24.dp))
                Button(
                    onClick = {
                        LocaleManager.info("Écran de choix initial : « Continue » touché avec ${selected.code} (${selected.nativeName}).")
                        onConfirm(selected)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.language_picker_continue))
                }
            }
        }
    }
}