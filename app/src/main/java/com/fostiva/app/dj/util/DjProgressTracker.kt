package com.fostiva.app.dj.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * État courant de l'analyse profonde DJ IA, à afficher dans les réglages.
 *
 * Compteurs : voir DjReadiness.countsOf (source unique) — [analyzedCount] = morceaux ACTIFS à embedding exploitable,
 * [skippedCount] = morceaux actifs traités mais inutilisables, [librarySize] = morceaux actifs (fichier présent).
 *
 * [isWaitingForBackground] : le worker est « en cours » mais SUSPENDU parce que l'application est au premier plan (l'analyse
 * automatique ne travaille qu'en arrière-plan). L'écran doit alors afficher « en pause » et laisser « Forcer l'analyse » actif :
 * avant ce champ, la page annonçait « Analyse en cours… » et bloquait le bouton alors que rien ne progressait.
 */
data class DjAnalysisProgress(
    val analyzedCount: Int = 0,
    val skippedCount: Int = 0,
    val librarySize: Int = 0,
    val indexedCount: Int = 0,
    val isRunning: Boolean = false,
    val isWaitingForBackground: Boolean = false,
    /** Disjoncteur « plantage systémique » actif (voir DjCrashGuard) : l'analyse ne démarre pas tant que l'utilisateur ne la force pas. */
    val isSuspended: Boolean = false,
    val isReady: Boolean = false,
) {
    /** Fraction [0,1] pour la barre de progression — 0 si bibliothèque vide/pas encore connue. */
    val fraction: Float
        get() = if (librarySize <= 0) 0f else (analyzedCount.toFloat() / librarySize.toFloat()).coerceIn(0f, 1f)
}

/**
 * Fostiva — DJ IA : source unique de vérité pour la progression de l'analyse,
 * partagée entre [com.fostiva.app.dj.analysis.DjDeepAnalysisWorker] (écrivain)
 * et l'écran de réglages (lecteur, via un StateFlow toujours à jour — plus fiable
 * que d'observer WorkManager, dont les données de progression ne survivent pas
 * forcément entre deux exécutions séparées du worker).
 */
@Singleton
class DjProgressTracker @Inject constructor() {
    private val _progress = MutableStateFlow(DjAnalysisProgress())
    val progress: StateFlow<DjAnalysisProgress> = _progress.asStateFlow()

    fun update(transform: (DjAnalysisProgress) -> DjAnalysisProgress) {
        _progress.value = transform(_progress.value)
    }
}