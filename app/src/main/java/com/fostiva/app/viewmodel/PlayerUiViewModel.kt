package com.fostiva.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.ui.player.NotubeLink
import com.fostiva.app.ui.player.PlayerUiLog
import com.fostiva.app.util.AppVersion
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Fostiva — Passerelle de logs pour les composants UI de l'écran Lecture (barre du haut,
 * disclaimer Notube) : ces composables n'ont pas d'accès Hilt direct, ils écrivent donc dans le
 * fichier de log commun (catégorie UI) via ce ViewModel.
 *
 * AJOUT — accord aux conditions du lien Notube : ce ViewModel expose l'état de l'accord (version du texte acceptée, date) et
 * l'enregistre sur le téléphone ([acceptNotubeTerms]) : c'est la PREUVE locale que l'utilisateur a coché la case.
 * Il expose aussi l'état des Outils externes ([externalToolsConsentAt]), qui conditionne le bouton de téléchargement.
 */
@HiltViewModel
class PlayerUiViewModel @Inject constructor(
    private val log: PlayerUiLog,
    private val prefs: UserPreferences,
) : ViewModel() {

    /** Version du texte des conditions Notube déjà acceptée (0 = jamais). Chargée dès la création : prête avant le premier clic. */
    val notubeConsentVersion: StateFlow<Int> =
        prefs.notubeConsentVersion.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Date/heure (ms) de l'accord (0 = jamais). */
    val notubeConsentAt: StateFlow<Long> =
        prefs.notubeConsentAt.stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    /**
     * Date (ms) du consentement aux « Outils externes » (0 = désactivés, état par défaut). Le bouton de téléchargement de la
     * barre du haut n'ouvre le site que si cette valeur est > 0 (voir PlayerTopBar).
     */
    val externalToolsConsentAt: StateFlow<Long> =
        prefs.externalToolsConsentAt.stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    /** Enregistre l'accord : version du texte + date/heure + version de l'application, puis l'écrit dans le fichier de log. */
    fun acceptNotubeTerms() {
        val now = System.currentTimeMillis()
        viewModelScope.launch {
            prefs.setNotubeConsent(NotubeLink.TERMS_VERSION, now, AppVersion.NAME)
            log.i("Notube", "ACCORD enregistré sur le téléphone : conditions v${NotubeLink.TERMS_VERSION} · horodatage=$now · application ${AppVersion.NAME} (case cochée par l'utilisateur).")
        }
    }

    fun i(tag: String, message: String) = log.i(tag, message)
    fun w(tag: String, message: String) = log.w(tag, message)
    fun e(tag: String, message: String, throwable: Throwable? = null) = log.e(tag, message, throwable)
    fun section(title: String) = log.section(title)
}