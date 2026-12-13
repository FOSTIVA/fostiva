package com.fostiva.app.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.fostiva.app.i18n.AppLanguage

/**
 * Fostiva — Menu déroulant de choix de langue, partagé par l'écran du premier démarrage et par
 * Préférences › Langue (un seul composant : même aspect, même comportement).
 *
 * Chaque langue est écrite DANS sa propre langue ([AppLanguage.nativeName]) : on la reconnaît même
 * sans lire la langue courante. La liste vient de [AppLanguage.entries] : ajouter une langue à l'enum
 * suffit pour qu'elle apparaisse ici.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanguageDropdown(
    selected: AppLanguage,
    onSelected: (AppLanguage) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    onMenuToggled: (expanded: Boolean) -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = {
            expanded = it
            onMenuToggled(it)
        },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = selected.nativeName,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Language,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor()
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = {
                expanded = false
                onMenuToggled(false)
            },
        ) {
            AppLanguage.entries.forEach { language ->
                DropdownMenuItem(
                    text = { Text(language.nativeName) },
                    trailingIcon = {
                        if (language == selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onMenuToggled(false)
                        onSelected(language)
                    },
                )
            }
        }
    }
}