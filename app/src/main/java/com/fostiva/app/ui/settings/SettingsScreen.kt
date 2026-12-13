package com.fostiva.app.ui.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fostiva.app.ui.tutorial.TutorialTarget
import com.fostiva.app.ui.tutorial.tutorialTarget
import com.fostiva.app.R
import com.fostiva.app.data.model.MixMode
import com.fostiva.app.externaltools.ExternalTools
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.util.AppVersion
import com.fostiva.app.ui.update.ApkUpdateDialogs
import com.fostiva.app.viewmodel.ApkUpdateViewModel
import com.fostiva.app.viewmodel.SettingsViewModel

/**
 * Fostiva — Page Préférences (page principale).
 *
 * RÉORGANISATION : une page claire en sections, chacune avec une hiérarchie constante :
 *
 *   LECTURE                  Égaliseur (direct) · Transitions entre les morceaux (sous-page)
 *   MUSIQUE ET INTELLIGENCE  Bibliothèque · DJ IA · Personnalisation et statistiques (sous-pages)
 *   APPLICATION              Apparence · Langue · Autorisations (sous-pages) · Mises à jour (choix d'un fichier téléchargé)
 *   AIDE                     Tutoriels · FAQ · Aide et diagnostic (sous-pages)
 *   INFORMATIONS LÉGALES     Confidentialité · Crédits et licences (sous-pages)
 *   OUTILS EXTERNES          (seulement si compilé) lien facultatif vers un site tiers, désactivé par défaut
 *   À PROPOS                 Version, moteur audio, développeur et contact (direct)
 *
 * Règle : ce qui doit rester à portée de pouce (égaliseur, contact) est affiché ici ; tout le reste ouvre
 * une sous-page ([SettingsPage]) dont la ligne résume l'état courant. Chaque sous-page est une entrée de la
 * pile de navigation de FostivaApp : bouton retour système, rotation et journal fonctionnent comme ailleurs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onOpenPage: (SettingsPage) -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
    updateViewModel: ApkUpdateViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val themeMode       by viewModel.themeMode.collectAsState()
    val backgroundMode  by viewModel.backgroundMode.collectAsState()
    val hasWallpaper    by viewModel.hasWallpaper.collectAsState()
    val mixMode         by viewModel.mixMode.collectAsState()
    val fmixIntensity   by viewModel.fmixIntensity.collectAsState()
    val autoScan        by viewModel.autoScanEnabled.collectAsState()
    val libraryStats    by viewModel.libraryStats.collectAsState()
    val excluded        by viewModel.excludedFolders.collectAsState()
    val permissions     by viewModel.permissionStatus.collectAsState()
    val eqEnabled       by viewModel.eqEnabled.collectAsState()
    val eqBands         by viewModel.eqBands.collectAsState()
    val eqPreset        by viewModel.eqPreset.collectAsState()
    val rememberListenMode by viewModel.rememberListenMode.collectAsState()
    val rememberLastSong   by viewModel.rememberLastSong.collectAsState()

    LaunchedEffect(Unit) { viewModel.onPageOpened("Préférences") }
    // État frais à chaque retour sur la page (résumés des autorisations et de la bibliothèque)
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.refreshPermissions()
            viewModel.refreshLibraryStats()
        }
    }

    // ── Mises à jour : choix du fichier téléchargé (sélecteur de fichiers d'Android, aucune autorisation) ──
    val updateResult by updateViewModel.result.collectAsState()
    val pickerErrorText = stringResource(R.string.update_picker_error)
    val openFilesErrorText = stringResource(R.string.update_open_files_error)
    val updatePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        updateViewModel.onFilePicked(uri)
    }

    val missingPermissions = listOf(permissions.storage, permissions.notifications, permissions.localNetwork).count { !it }

    // INTERNATIONALISATION — textes résolus ici (contexte Compose localisé) puis utilisés dans les lambdas non composables.
    val noEmailAppText = stringResource(R.string.settings_about_no_email)
    val librarySubtitle = buildList {
        add(quantityString(R.plurals.count_tracks, libraryStats.total, libraryStats.total))
        add(stringResource(if (autoScan) R.string.settings_library_summary_auto_scan else R.string.settings_library_summary_manual_scan))
        if (excluded.isNotEmpty()) add(quantityString(R.plurals.settings_library_summary_excluded, excluded.size, excluded.size))
    }.joinToString(" · ")
    val appearanceSubtitle = stringResource(
        if (hasWallpaper) R.string.settings_appearance_summary_wallpaper else R.string.settings_appearance_summary,
        stringResource(themeMode.labelRes),
        stringResource(backgroundMode.labelRes),
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title  = { Text(stringResource(R.string.settings_title)) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
        ) {

            // ── Lecture ───────────────────────────────────────────────────────
            SettingsSectionHeader(stringResource(R.string.settings_section_playback))
            // AJOUT (tutoriels) : le Box repère la section (aucun changement de mise en page : EqualizerSection remplit la largeur).
            Box(modifier = Modifier.tutorialTarget(TutorialTarget.SETTINGS_EQUALIZER)) {
                EqualizerSection(
                    isEnabled            = eqEnabled,
                    selectedPreset       = eqPreset,
                    presets              = viewModel.getPresetNames(),
                    bandGains            = eqBands.map { it.gainDb },
                    onToggle             = viewModel::setEqEnabled,
                    onPresetSelect       = viewModel::loadEqPreset,
                    onBandChange         = viewModel::setEqBandGain,
                    onBandChangeFinished = viewModel::onEqBandChangeFinished,
                )
            }
            SettingsDivider()
            SettingsNavRow(
                icon     = SettingsPage.TRANSITIONS.icon,
                title    = stringResource(SettingsPage.TRANSITIONS.titleRes),
                subtitle = if (mixMode == MixMode.FMIX) "${stringResource(mixMode.labelRes)} · ${stringResource(fmixIntensity.labelRes)}" else stringResource(mixMode.labelRes),
                onClick  = { onOpenPage(SettingsPage.TRANSITIONS) },
                modifier = Modifier.tutorialTarget(TutorialTarget.SETTINGS_TRANSITIONS),
            )
            SettingsNavRow(
                icon     = SettingsPage.PLAYBACK_MEMORY.icon,
                title    = stringResource(SettingsPage.PLAYBACK_MEMORY.titleRes),
                subtitle = stringResource(
                    R.string.settings_memory_summary,
                    stringResource(if (rememberListenMode) R.string.settings_memory_on else R.string.settings_memory_off),
                    stringResource(if (rememberLastSong) R.string.settings_memory_on else R.string.settings_memory_off),
                ),
                onClick  = { onOpenPage(SettingsPage.PLAYBACK_MEMORY) },
            )

            // ── Musique et intelligence ───────────────────────────────────────
            SettingsSectionHeader(stringResource(R.string.settings_section_music_ai))
            SettingsNavRow(
                icon     = SettingsPage.LIBRARY.icon,
                title    = stringResource(SettingsPage.LIBRARY.titleRes),
                subtitle = librarySubtitle,
                onClick  = { onOpenPage(SettingsPage.LIBRARY) },
                modifier = Modifier.tutorialTarget(TutorialTarget.SETTINGS_LIBRARY),
            )
            SettingsNavRow(
                icon     = SettingsPage.DJ_AI.icon,
                title    = stringResource(SettingsPage.DJ_AI.titleRes),
                subtitle = stringResource(R.string.settings_dj_ai_summary),
                onClick  = { onOpenPage(SettingsPage.DJ_AI) },
                modifier = Modifier.tutorialTarget(TutorialTarget.SETTINGS_DJ),
            )
            SettingsNavRow(
                icon     = SettingsPage.PERSONALIZATION.icon,
                title    = stringResource(SettingsPage.PERSONALIZATION.titleRes),
                subtitle = stringResource(R.string.settings_personalization_summary),
                onClick  = { onOpenPage(SettingsPage.PERSONALIZATION) },
            )

            // ── Application ───────────────────────────────────────────────────
            SettingsSectionHeader(stringResource(R.string.settings_section_app))
            SettingsNavRow(
                icon     = SettingsPage.APPEARANCE.icon,
                title    = stringResource(SettingsPage.APPEARANCE.titleRes),
                subtitle = appearanceSubtitle,
                onClick  = { onOpenPage(SettingsPage.APPEARANCE) },
                modifier = Modifier.tutorialTarget(TutorialTarget.SETTINGS_APPEARANCE),
            )
            SettingsNavRow(
                icon     = SettingsPage.LANGUAGE.icon,
                title    = stringResource(SettingsPage.LANGUAGE.titleRes),
                subtitle = LocaleManager.effectiveLanguage(context).nativeName,
                onClick  = { onOpenPage(SettingsPage.LANGUAGE) },
            )
            SettingsNavRow(
                icon     = SettingsPage.PERMISSIONS.icon,
                title    = stringResource(SettingsPage.PERMISSIONS.titleRes),
                subtitle = if (missingPermissions == 0) stringResource(R.string.settings_permissions_all_granted)
                else quantityString(R.plurals.settings_permissions_missing, missingPermissions, missingPermissions),
                onClick  = { onOpenPage(SettingsPage.PERMISSIONS) },
            )
            // Mises à jour : l'utilisateur choisit le fichier téléchargé ; Fostiva le vérifie (version, signature) puis l'envoie vers ses fichiers.
            SettingsNavRow(
                icon     = Icons.Rounded.SystemUpdate,
                title    = stringResource(R.string.settings_update_title),
                subtitle = stringResource(R.string.settings_update_summary, AppVersion.NAME),
                onClick  = {
                    updateViewModel.onPickerRequested()
                    runCatching { updatePicker.launch(arrayOf(APK_MIME_TYPE, GENERIC_BINARY_MIME_TYPE)) }.onFailure {
                        updateViewModel.onPickerUnavailable(it)
                        Toast.makeText(context, pickerErrorText, Toast.LENGTH_LONG).show()
                    }
                },
            )

            // ── Aide ──────────────────────────────────────────────────────────
            SettingsSectionHeader(stringResource(R.string.settings_section_help))
            SettingsNavRow(
                icon     = SettingsPage.TUTORIALS.icon,
                title    = stringResource(SettingsPage.TUTORIALS.titleRes),
                subtitle = stringResource(R.string.settings_tutorials_summary),
                onClick  = { onOpenPage(SettingsPage.TUTORIALS) },
            )
            SettingsNavRow(
                icon     = SettingsPage.FAQ.icon,
                title    = stringResource(SettingsPage.FAQ.titleRes),
                subtitle = stringResource(R.string.settings_faq_summary),
                onClick  = { onOpenPage(SettingsPage.FAQ) },
            )
            SettingsNavRow(
                icon     = SettingsPage.DIAGNOSTIC.icon,
                title    = stringResource(SettingsPage.DIAGNOSTIC.titleRes),
                subtitle = stringResource(R.string.settings_diagnostic_summary),
                onClick  = { onOpenPage(SettingsPage.DIAGNOSTIC) },
            )

            // ── Informations légales ──────────────────────────────────────────
            SettingsSectionHeader(stringResource(R.string.settings_section_legal))
            SettingsNavRow(
                icon     = SettingsPage.PRIVACY.icon,
                title    = stringResource(SettingsPage.PRIVACY.titleRes),
                subtitle = stringResource(R.string.settings_privacy_summary),
                onClick  = { onOpenPage(SettingsPage.PRIVACY) },
            )
            SettingsNavRow(
                icon     = SettingsPage.CREDITS.icon,
                title    = stringResource(SettingsPage.CREDITS.titleRes),
                subtitle = stringResource(R.string.settings_credits_summary),
                onClick  = { onOpenPage(SettingsPage.CREDITS) },
            )

            // ── Outils externes (uniquement si la fonction est compilée dans cet APK) ──
            // Désactivée par défaut, hors des écrans principaux ; la ligne ouvre une sous-page où l'on active (avec consentement).
            if (ExternalTools.IS_AVAILABLE) {
                SettingsSectionHeader(stringResource(R.string.settings_section_external_tools))
                SettingsNavRow(
                    icon     = SettingsPage.EXTERNAL_TOOLS.icon,
                    title    = stringResource(SettingsPage.EXTERNAL_TOOLS.titleRes),
                    subtitle = stringResource(R.string.settings_external_tools_summary),
                    onClick  = { onOpenPage(SettingsPage.EXTERNAL_TOOLS) },
                )
            }

            // ── À propos (direct : pas de sous-page) ──────────────────────────
            SettingsSectionHeader(stringResource(R.string.settings_section_about))
            SettingsInfoRow(stringResource(R.string.settings_about_version), AppVersion.NAME)
            SettingsInfoRow(stringResource(R.string.settings_about_audio_engine), AppVersion.AUDIO_ENGINE)
            SettingsInfoRow(stringResource(R.string.settings_about_developer), AppVersion.DEVELOPER)
            SettingsInfoRow(
                label   = stringResource(R.string.settings_about_contact),
                value   = AppVersion.CONTACT_EMAIL,
                onClick = {
                    viewModel.logAction("À propos", "Contact développeur : ouverture du client e-mail (${AppVersion.CONTACT_EMAIL}).")
                    val intent = Intent(Intent.ACTION_SENDTO).apply {
                        data = Uri.parse("mailto:${AppVersion.CONTACT_EMAIL}")
                        putExtra(Intent.EXTRA_SUBJECT, "Fostiva ${AppVersion.NAME}")
                    }
                    runCatching { context.startActivity(intent) }.onFailure {
                        viewModel.logAction("À propos", "Aucun client e-mail disponible : ${it.message}")
                        Toast.makeText(context, noEmailAppText, Toast.LENGTH_SHORT).show()
                    }
                },
            )

            Spacer(Modifier.height(24.dp))
        }
    }

    // Résultat de la vérification du fichier choisi (valable → « Ouvrir mes fichiers » ; sinon message explicatif).
    ApkUpdateDialogs(
        result      = updateResult,
        onOpenFiles = {
            val outcome = runCatching { context.startActivity(updateViewModel.openFilesIntent()) }
            updateViewModel.onOpenFilesResult(outcome.exceptionOrNull())
            if (outcome.isFailure) Toast.makeText(context, openFilesErrorText, Toast.LENGTH_LONG).show()
        },
        onDismiss   = { updateViewModel.onDismiss("l'utilisateur ferme la boîte (« Plus tard » / « OK »)") },
    )
}

/** Types de fichier proposés par le sélecteur : un APK est « application/vnd.android.package-archive » (ou, selon le navigateur, un binaire générique). */
private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
private const val GENERIC_BINARY_MIME_TYPE = "application/octet-stream"