package com.fostiva.app.util

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import timber.log.Timber

/**
 * Fostiva — Extensions Kotlin : Flow / Coroutines
 *
 * Wrappers réutilisables pour les patterns communs :
 *   - [Result] wrapping avec gestion d'erreur
 *   - État de chargement
 */

// ── Sealed class UI State ──────────────────────────────────────────────────

/**
 * Représente les trois états possibles d'une donnée asynchrone dans l'UI.
 * Utilisé par tous les ViewModels pour exposer les listes de l'onglet Audio,
 * des playlists, etc.
 *
 * Usage dans un ViewModel :
 *   val songs: StateFlow<UiState<List<Song>>> = songRepository
 *       .observeAllSongs()
 *       .asUiState()
 *       .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)
 */
sealed class UiState<out T> {
    data object Loading : UiState<Nothing>()
    data class  Success<T>(val data: T) : UiState<T>()
    data class  Error(val message: String, val cause: Throwable? = null) : UiState<Nothing>()
}

/**
 * Transforme un [Flow<T>] en [Flow<UiState<T>>] :
 *   - Émet [UiState.Loading] au démarrage
 *   - Mappe chaque émission en [UiState.Success]
 *   - Capture les exceptions en [UiState.Error]
 *
 * @param tag   Tag Timber pour les logs d'erreur. Par défaut : nom du type.
 */
fun <T> Flow<T>.asUiState(tag: String = "Flow"): Flow<UiState<T>> =
    this
        .map<T, UiState<T>> { UiState.Success(it) }
        .onStart { emit(UiState.Loading) }
        .catch { e ->
            Timber.e(e, "$tag — erreur inattendue")
            emit(UiState.Error(e.localizedMessage ?: "Erreur inconnue", e))
        }

/**
 * Variante de [asUiState] qui accepte une valeur initiale au lieu de Loading.
 * Utile quand la liste vide est un état valide distinct du chargement.
 */
fun <T> Flow<T>.asUiStateWithDefault(default: T, tag: String = "Flow"): Flow<UiState<T>> =
    this
        .map<T, UiState<T>> { UiState.Success(it) }
        .onStart { emit(UiState.Success(default)) }
        .catch { e ->
            Timber.e(e, "$tag — erreur inattendue")
            emit(UiState.Error(e.localizedMessage ?: "Erreur inconnue", e))
        }

// ── Helpers inline ─────────────────────────────────────────────────────────

/** Retourne la donnée si [UiState.Success], sinon null. */
fun <T> UiState<T>.dataOrNull(): T? = (this as? UiState.Success)?.data

/** True si l'état est [UiState.Loading]. */
val UiState<*>.isLoading: Boolean get() = this is UiState.Loading

/** True si l'état est [UiState.Error]. */
val UiState<*>.isError: Boolean get() = this is UiState.Error
