package com.fostiva.app.ui.settings

import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.dj.ui.DjSettingsPage
import com.fostiva.app.ui.settings.credits.CreditsSettingsPage
import com.fostiva.app.viewmodel.SettingsViewModel
import kotlinx.coroutines.flow.Flow

/**
 * Fostiva — Aiguilleur des sous-pages de Préférences.
 *
 * Reçoit la [SettingsPage] du sommet de la pile de navigation et affiche la page correspondante.
 * Journalise l'ouverture (catégorie SETTINGS) et affiche les messages brefs du ViewModel.
 */
@Composable
fun SettingsPageHost(
    page: SettingsPage,
    onBack: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestWifiPermission: () -> Unit,
    onOpenFolderPicker: () -> Unit,
    folderPickerEvents: Flow<Uri?>,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    LaunchedEffect(page) { viewModel.onPageOpened(page.title) }

    val toastMessage by viewModel.settingsToastMessage.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(toastMessage) {
        toastMessage?.let { msg ->
            Toast.makeText(context, msg.asString(context), Toast.LENGTH_LONG).show()
            viewModel.consumeToast()
        }
    }

    when (page) {
        SettingsPage.LIBRARY         -> LibrarySettingsPage(
            onBack = onBack,
            onOpenFolderPicker = onOpenFolderPicker,
            folderPickerEvents = folderPickerEvents,
        )
        SettingsPage.DJ_AI           -> DjSettingsPage(onBack = onBack)
        SettingsPage.PERSONALIZATION -> PersonalizationSettingsPage(onBack = onBack)
        SettingsPage.TRANSITIONS     -> TransitionsSettingsPage(onBack = onBack)
        SettingsPage.PLAYBACK_MEMORY -> PlaybackMemorySettingsPage(onBack = onBack)
        SettingsPage.APPEARANCE      -> AppearanceSettingsPage(onBack = onBack)
        SettingsPage.LANGUAGE        -> LanguageSettingsPage(onBack = onBack)
        SettingsPage.PERMISSIONS     -> PermissionsSettingsPage(
            onBack = onBack,
            onRequestAudioPermission = onRequestAudioPermission,
            onRequestNotificationPermission = onRequestNotificationPermission,
            onRequestWifiPermission = onRequestWifiPermission,
        )
        SettingsPage.TUTORIALS       -> TutorialsSettingsPage(onBack = onBack)
        SettingsPage.FAQ             -> FaqSettingsPage(onBack = onBack)
        SettingsPage.PRIVACY         -> PrivacySettingsPage(onBack = onBack)
        SettingsPage.DIAGNOSTIC      -> DiagnosticSettingsPage(onBack = onBack)
        SettingsPage.CREDITS         -> CreditsSettingsPage(onBack = onBack)
        SettingsPage.EXTERNAL_TOOLS  -> ExternalToolsSettingsPage(onBack = onBack)
    }
}