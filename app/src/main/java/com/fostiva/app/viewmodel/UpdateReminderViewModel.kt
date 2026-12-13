package com.fostiva.app.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.util.UpdateReminder
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Fostiva — État de la bannière de rappel de mise à jour (règles : voir [UpdateReminder]).
 *
 * NOUVEAU FICHIER. La décision d'affichage est prise UNE FOIS au lancement de l'écran principal (pas de bannière qui surgit
 * en cours d'écoute). Chaque décision et chaque bouton touché sont écrits dans le fichier de log commun (catégorie UPDATE).
 */
@HiltViewModel
class UpdateReminderViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: UserPreferences,
    private val log: DjLogger,
) : ViewModel() {

    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    /** Date de référence (ms) affichée dans le texte de la bannière. */
    private val _referenceMs = MutableStateFlow(0L)
    val referenceMs: StateFlow<Long> = _referenceMs.asStateFlow()

    init {
        viewModelScope.launch { evaluate() }
    }

    private suspend fun evaluate() {
        val now = System.currentTimeMillis()
        val installed = UpdateReminder.installTimeMs(context)
        val upToDate = prefs.updateUpToDateAt.first()
        val snoozed = prefs.updateSnoozedUntil.first()
        val show = UpdateReminder.shouldShow(now, installed, upToDate, snoozed)
        _referenceMs.value = UpdateReminder.referenceTimeMs(installed, upToDate)
        log.log(
            DjLogger.Category.UPDATE,
            "Rappel de mise à jour : ${if (show) "AFFICHÉ" else "masqué"} — installation=$installed · dernier « à jour »=$upToDate · " +
                    "reporté jusqu'à=$snoozed · seuil=${UpdateReminder.REMIND_AFTER_DAYS} j · maintenant=$now",
        )
        _visible.value = show
    }

    /** « Voir la dernière version » : le navigateur est ouvert par l'écran ; on reporte au lendemain (on ignore si l'utilisateur met à jour). */
    fun onSeeLatest(error: Throwable?) {
        if (error == null) {
            log.log(DjLogger.Category.UPDATE, "« Voir la dernière version » touché → navigateur ouvert (page de téléchargement) ; bannière reportée à demain.")
        } else {
            log.logWarn(DjLogger.Category.UPDATE, "« Voir la dernière version » : ÉCHEC d'ouverture du navigateur : ${error.javaClass.simpleName}: ${error.message}")
        }
        snoozeUntilTomorrow()
    }

    /** « Plus tard » : la bannière revient demain. */
    fun onLater() {
        log.log(DjLogger.Category.UPDATE, "« Plus tard » touché → bannière reportée à demain.")
        snoozeUntilTomorrow()
    }

    /** « Je suis à jour » : le décompte des 20 jours repart de zéro. */
    fun onUpToDate() {
        log.log(DjLogger.Category.UPDATE, "« Je suis à jour » touché → décompte de ${UpdateReminder.REMIND_AFTER_DAYS} jours remis à zéro.")
        _visible.value = false
        viewModelScope.launch { prefs.confirmUpToDate(System.currentTimeMillis()) }
    }

    private fun snoozeUntilTomorrow() {
        _visible.value = false
        viewModelScope.launch { prefs.setUpdateSnoozedUntil(System.currentTimeMillis() + UpdateReminder.SNOOZE_MS) }
    }
}