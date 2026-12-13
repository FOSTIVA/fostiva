package com.fostiva.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.data.model.BackgroundMode
import com.fostiva.app.data.model.ThemeMode
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.ui.background.CustomWallpaperLayer
import com.fostiva.app.ui.background.WallpaperBlur
import com.fostiva.app.viewmodel.SettingsViewModel

/**
 * Fostiva — Préférences › Apparence.
 *
 *  - Thème (Système / Clair / Sombre) : appliqué immédiatement à toute l'app par FostivaApp
 *    (et à l'écran de démarrage par SplashActivity) ;
 *  - Couleurs : palette Fostiva (défaut) ou couleurs du téléphone (Material You, Android 12+) — interrupteur ;
 *  - Fond d'écran personnalisé : une image du téléphone posée sous les pages Audio, Playlists et Préférences,
 *    recouverte d'un voile de lisibilité réglable (blanc en thème clair, sombre en thème sombre) ;
 *  - Fond de la page Lecture et du widget : dynamique complet (défaut), pochettes uniquement, fond personnalisé
 *    seul, ou aucun. Sans pochette, le mode « complet » affiche la scène lumineuse animée ; un interrupteur permet d'y afficher
 *    ou non les faisceaux (spotlights) — désactivés par défaut.
 *
 * ➕ Cette page est faite pour être étoffée : ajouter simplement une section ci-dessous.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AppearanceSettingsPage(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val themeMode by viewModel.themeMode.collectAsState()
    val useSystemColors by viewModel.useSystemColors.collectAsState()
    val systemColorsSupported = viewModel.systemColorsSupported
    val backgroundMode by viewModel.backgroundMode.collectAsState()
    val wallpaperPath by viewModel.wallpaperPath.collectAsState()
    val savedVeil by viewModel.wallpaperVeil.collectAsState()
    val savedBlur by viewModel.wallpaperBlur.collectAsState()
    val showSpotlights by viewModel.showSpotlights.collectAsState()
    val spotlightsSupported = viewModel.spotlightsSupported
    val autoCollapseGenres by viewModel.autoCollapseGenres.collectAsState()
    val rememberSorts by viewModel.rememberSorts.collectAsState()
    val searchHistoryEnabled by viewModel.searchHistoryEnabled.collectAsState()
    var confirmClearHistory by remember { mutableStateOf(false) }

    // Le curseur suit le doigt sans attendre l'écriture des préférences ; la valeur est enregistrée à chaque pas.
    var veil by remember(savedVeil) { mutableFloatStateOf(savedVeil) }
    var blur by remember(savedBlur) { mutableFloatStateOf(savedBlur) }
    val blurSupported = WallpaperBlur.isSupported

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.setWallpaperFrom(uri)
    }

    SettingsSubPageScaffold(title = stringResource(SettingsPage.APPEARANCE.titleRes), onBack = onBack) {

        SettingsSectionHeader(stringResource(R.string.settings_appearance_theme))
        SettingsHint(stringResource(R.string.settings_appearance_theme_desc))
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 20.dp),
        ) {
            ThemeMode.entries.forEach { mode ->
                FilterChip(
                    selected = themeMode == mode,
                    onClick = { viewModel.setThemeMode(mode) },
                    label = { Text(stringResource(mode.labelRes)) },
                )
            }
        }

        SettingsDivider()

        // ── Couleurs ────────────────────────────────────────────────────────
        // Par défaut (interrupteur éteint) : la palette Fostiva est appliquée partout, quel que soit le fond d'écran
        // du téléphone. Allumé : couleurs du système (Material You, Android 12+).
        SettingsSectionHeader(stringResource(R.string.settings_appearance_colors))
        SettingsHint(stringResource(R.string.settings_appearance_colors_desc))
        Spacer(Modifier.height(8.dp))
        SettingsSwitchRow(
            title    = stringResource(R.string.settings_appearance_system_colors),
            subtitle = stringResource(R.string.settings_appearance_system_colors_desc),
            checked  = useSystemColors && systemColorsSupported,
            onCheckedChange = viewModel::setUseSystemColors,
            enabled  = systemColorsSupported,
        )
        if (!systemColorsSupported) {
            SettingsHint(stringResource(R.string.settings_appearance_system_colors_unsupported))
        }

        SettingsDivider()

        // ── Fond d'écran personnalisé ───────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_appearance_wallpaper))
        SettingsHint(stringResource(R.string.settings_appearance_wallpaper_desc))
        Spacer(Modifier.height(12.dp))

        WallpaperPreview(
            path = wallpaperPath,
            veilAlpha = veil,
            blur = blur,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(12.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            Button(
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (wallpaperPath == null) R.string.settings_appearance_wallpaper_choose else R.string.settings_appearance_wallpaper_change))
            }
            if (wallpaperPath != null) {
                OutlinedButton(
                    onClick = { viewModel.clearWallpaper() },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_appearance_wallpaper_remove))
                }
            }
        }

        if (wallpaperPath != null) {
            Spacer(Modifier.height(16.dp))
            SettingsLabel(stringResource(R.string.settings_appearance_veil, Math.round(veil * 100)))
            Slider(
                value = veil,
                onValueChange = { veil = it; viewModel.setWallpaperVeil(it) },
                onValueChangeFinished = { viewModel.onWallpaperVeilCommitted(veil) },
                valueRange = UserPreferences.Defaults.WALLPAPER_VEIL_MIN..UserPreferences.Defaults.WALLPAPER_VEIL_MAX,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            SettingsHint(stringResource(R.string.settings_appearance_veil_desc))

            // Flou de l'image (0 % = nette, par défaut). Même technique que les pochettes : Android 12+ seulement.
            // En dessous, le curseur est désactivé et une note explique pourquoi.
            Spacer(Modifier.height(16.dp))
            SettingsLabel(stringResource(R.string.settings_appearance_blur, if (blurSupported) Math.round(blur * 100) else 0))
            Slider(
                value = if (blurSupported) blur else 0f,
                onValueChange = { blur = it; viewModel.setWallpaperBlur(it) },
                onValueChangeFinished = { viewModel.onWallpaperBlurCommitted(blur, blurSupported) },
                valueRange = UserPreferences.Defaults.WALLPAPER_BLUR_MIN..UserPreferences.Defaults.WALLPAPER_BLUR_MAX,
                enabled = blurSupported,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            SettingsHint(stringResource(if (blurSupported) R.string.settings_appearance_blur_desc else R.string.settings_appearance_blur_unsupported))
        }

        SettingsDivider()

        // ── Fond de la page Lecture et du widget ────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_appearance_player_background))
        SettingsHint(stringResource(R.string.settings_appearance_player_background_desc))
        Spacer(Modifier.height(8.dp))
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 20.dp),
        ) {
            BackgroundMode.entries.forEach { mode ->
                BackgroundModeCard(
                    mode = mode,
                    selected = backgroundMode == mode,
                    onClick = { viewModel.setBackgroundMode(mode) },
                )
            }
        }
        if ((backgroundMode == BackgroundMode.DYNAMIC_ART_ONLY || backgroundMode == BackgroundMode.WALLPAPER_ONLY) && wallpaperPath == null) {
            Spacer(Modifier.height(8.dp))
            SettingsHint(stringResource(R.string.settings_appearance_no_wallpaper_note))
        }
        // Spotlights : seulement avec le mode « dynamique complet » (seul mode qui affiche la scène animée sans pochette).
        // Désactivés par défaut ; grisés + expliqués sur un appareil trop limité (voir DeviceCapability).
        if (backgroundMode == BackgroundMode.DYNAMIC_FULL) {
            Spacer(Modifier.height(8.dp))
            SettingsSwitchRow(
                title    = stringResource(R.string.settings_appearance_spotlights),
                subtitle = stringResource(R.string.settings_appearance_spotlights_desc),
                checked  = showSpotlights && spotlightsSupported,
                onCheckedChange = viewModel::setShowSpotlights,
                enabled  = spotlightsSupported,
            )
            if (!spotlightsSupported) {
                SettingsHint(stringResource(R.string.capability_unsupported_message))
            }
        }

        SettingsDivider()

        // ── Page Audio ──────────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_appearance_audio_page))
        SettingsSwitchRow(
            title    = stringResource(R.string.settings_appearance_genres_collapse),
            subtitle = stringResource(R.string.settings_appearance_genres_collapse_desc),
            checked  = autoCollapseGenres,
            onCheckedChange = viewModel::setAutoCollapseGenres,
        )
        SettingsSwitchRow(
            title    = stringResource(R.string.settings_appearance_remember_sorts),
            subtitle = stringResource(R.string.settings_appearance_remember_sorts_desc),
            checked  = rememberSorts,
            onCheckedChange = viewModel::setRememberSorts,
        )
        // AJOUT — historique de recherche : interrupteur (désactiver l'efface) + bouton « Effacer » (après confirmation).
        SettingsSwitchRow(
            title    = stringResource(R.string.settings_appearance_search_history),
            subtitle = stringResource(R.string.settings_appearance_search_history_desc),
            checked  = searchHistoryEnabled,
            onCheckedChange = viewModel::setSearchHistoryEnabled,
        )
        if (searchHistoryEnabled) {
            TextButton(
                onClick = { confirmClearHistory = true },
                modifier = Modifier.padding(horizontal = 12.dp),
            ) {
                Text(stringResource(R.string.settings_appearance_search_history_clear))
            }
        }

        // ➕ Futures options d'apparence ici (couleurs, densité, icône…).
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text(stringResource(R.string.settings_appearance_search_history_clear_title)) },
            text = { Text(stringResource(R.string.settings_appearance_search_history_clear_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearHistory = false
                    viewModel.clearSearchHistory()
                }) { Text(stringResource(R.string.settings_appearance_search_history_clear_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** Aperçu 16:9 du fond personnalisé (voile et flou compris), ou invitation à choisir une image. */
@Composable
private fun WallpaperPreview(path: String?, veilAlpha: Float, blur: Float, modifier: Modifier = Modifier) {
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (path != null) {
            CustomWallpaperLayer(
                path = path,
                veilColor = if (darkTheme) Color.Black else Color.White,
                veilAlpha = veilAlpha,
                blur = blur,
            )
            Text(
                stringResource(R.string.settings_appearance_preview),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.75f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Image, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.settings_appearance_no_image), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Une option du mode de fond : pastille radio, titre, description ; contour d'accent quand elle est choisie. */
@Composable
private fun BackgroundModeCard(mode: BackgroundMode, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(mode.labelRes), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(stringResource(mode.descriptionRes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}