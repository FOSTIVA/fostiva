package com.fostiva.app.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Fostiva — Signal « recharger toutes les pochettes ».
 *
 * NOUVEAU FICHIER. Émis par le rafraîchissement de la page Audio (tirer vers le bas, voir
 * [com.fostiva.app.viewmodel.AudioViewModel.refreshLibrary]) après avoir vidé les caches Coil.
 * Les vignettes (pistes, albums, artistes, genres) lisent [generation] via [rememberArtworkReloadGeneration] et
 * l'intègrent à leur clé de cache / de requête : quand le numéro change, chaque image refait sa requête au lieu de
 * garder un état d'erreur ou un chargement bloqué.
 */
object ArtworkReload {
    private val _generation = MutableStateFlow(0)
    val generation: StateFlow<Int> = _generation.asStateFlow()

    /** Passe à la génération suivante et la renvoie. */
    fun bump(): Int { _generation.value += 1; return _generation.value }
}

/** Numéro de génération courant (recompose l'appelant à chaque rechargement demandé). */
@Composable
fun rememberArtworkReloadGeneration(): Int {
    val gen by ArtworkReload.generation.collectAsState()
    return gen
}