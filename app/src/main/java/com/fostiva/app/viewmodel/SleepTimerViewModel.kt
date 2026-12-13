package com.fostiva.app.viewmodel

import androidx.lifecycle.ViewModel
import com.fostiva.app.timer.SleepTimerLog
import com.fostiva.app.timer.SleepTimerManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Fostiva — Façade UI du minuteur d'arrêt.
 *
 * Volontairement un ViewModel À PART (et non des ajouts dans PlayerViewModel) : le minuteur n'a
 * aucune dépendance avec la logique de lecture/DJ IA, et PlayerViewModel est déjà très chargé.
 * L'état réel vit dans [SleepTimerManager] (singleton) — ce ViewModel ne fait que l'exposer à
 * l'écran Lecture et à la page Minuteur, et leur permettre d'écrire dans le log TIMER.
 */
@HiltViewModel
class SleepTimerViewModel @Inject constructor(
    private val manager: SleepTimerManager,
    private val log: SleepTimerLog,
) : ViewModel() {

    val state: StateFlow<SleepTimerManager.State> = manager.state

    /**
     * Démarre/remplace le minuteur avec [hours] h [minutes] min ET/OU [songs] morceaux à suivre (0 à 99).
     *
     * Règle (les deux molettes à 00 sont un réglage valide) :
     *  - durée > 0, morceaux = 0   → critère durée seul ;
     *  - durée = 0, morceaux > 0   → critère morceaux seul ;
     *  - durée > 0, morceaux > 0   → les deux : le premier atteint coupe la musique ;
     *  - durée = 0, morceaux = 0   → arrêt à la fin du morceau en cours (critère morceaux, N = 0).
     * Le bouton « Démarrer » est donc toujours actif et c'est lui seul qui déclenche le minuteur.
     */
    fun start(hours: Int, minutes: Int, songs: Int, source: String) {
        val totalMinutes = hours * 60 + minutes
        val songsCriterion: Int? = if (songs > 0 || totalMinutes == 0) songs else null
        log.i(
            "ViewModel",
            "start($hours h $minutes min, morceaux=$songs, source=$source) → critère durée=" +
                    (if (totalMinutes > 0) "$totalMinutes min" else "aucun") +
                    ", critère morceaux=${songsCriterion ?: "aucun"}",
        )
        manager.start(totalMinutes * 60_000L, songsCriterion, source)
    }

    fun cancel(reason: String) = manager.cancel(reason)

    /** Pour que la page Minuteur (UI pure) écrive dans le même fichier de log, catégorie TIMER. */
    fun logUi(tag: String, message: String) = log.i(tag, message)
}