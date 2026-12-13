package com.fostiva.app.externaltools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.ui.settings.SettingsLog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Fostiva — ViewModel de la page Préférences › Outils externes.
 *
 * Le choix de l'utilisateur est UNE préférence : la date (ms) de son consentement, 0 = désactivé. Chaque étape (page ouverte,
 * fenêtre de consentement affichée / refusée / acceptée, retrait du consentement, ouverture du site) est écrite dans le
 * fichier de logs commun (catégorie SETTINGS) : on y retrouve ainsi la preuve de ce qui a été montré et décidé.
 */
@HiltViewModel
class ExternalToolsViewModel @Inject constructor(
    private val userPreferences: UserPreferences,
    private val log: SettingsLog,
) : ViewModel() {

    private companion object {
        const val TAG = "Outils externes"
        const val TIMEOUT_MS = 5_000L
    }

    /** Date du consentement en ms ; 0 = fonction désactivée (état par défaut). */
    val consentAt: StateFlow<Long> = userPreferences.externalToolsConsentAt
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), 0L)

    fun onPageOpened() {
        log.i(TAG, "page ouverte — fonction compilée : ${ExternalTools.IS_AVAILABLE}, site : ${ExternalTools.host}, " +
                "état : ${if (consentAt.value > 0L) "activée (consentement daté ${consentAt.value})" else "désactivée"}")
    }

    fun onConsentDialogShown() = log.i(TAG, "fenêtre de consentement affichée (notices, case à cocher décochée, bouton Annuler)")

    fun onConsentDialogDismissed() = log.i(TAG, "fenêtre de consentement fermée sans activer")

    fun grantConsent() {
        log.i(TAG, "consentement donné (case cochée, bouton Activer) → fonction activée")
        viewModelScope.launch { userPreferences.setExternalToolsConsent(true) }
    }

    fun withdrawConsent() {
        log.i(TAG, "consentement retiré → fonction désactivée")
        viewModelScope.launch { userPreferences.setExternalToolsConsent(false) }
    }

    fun onOpenRequested(success: Boolean) {
        if (success) log.i(TAG, "ouverture du site demandée : navigateur lancé (${ExternalTools.host}) — rien n'est envoyé par Fostiva")
        else log.w(TAG, "ouverture du site impossible (navigateur absent ou fonction non compilée)")
    }
}