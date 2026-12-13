package com.fostiva.app.viewmodel

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.util.ApkInspectResult
import com.fostiva.app.util.ApkUpdateChecker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Fostiva — État de la vérification d'un fichier de mise à jour (Préférences › Application › Mises à jour).
 *
 * NOUVEAU FICHIER. Fine couche entre l'écran et [ApkUpdateChecker] (singleton) : l'écran ne garde aucun état de vérification,
 * et chaque geste de l'utilisateur est écrit dans le journal commun (catégorie UPDATE).
 */
@HiltViewModel
class ApkUpdateViewModel @Inject constructor(
    private val checker: ApkUpdateChecker,
) : ViewModel() {

    /** Verdict à afficher dans une boîte de dialogue (null = aucune boîte). */
    val result: StateFlow<ApkInspectResult?> = checker.result

    /** L'utilisateur touche la ligne « Mises à jour » : le sélecteur de fichiers va s'ouvrir. */
    fun onPickerRequested() = checker.logAction("ligne « Mises à jour » touchée → ouverture du sélecteur de fichiers.")

    /** Retour du sélecteur : [uri] = fichier choisi, ou null si l'utilisateur est revenu sans choisir. */
    fun onFilePicked(uri: Uri?) {
        if (uri == null) {
            checker.logAction("sélecteur de fichiers fermé sans choix.")
            return
        }
        viewModelScope.launch { checker.inspect(uri) }
    }

    /** Aucun sélecteur de fichiers n'a pu s'ouvrir (téléphone sans application de fichiers). */
    fun onPickerUnavailable(error: Throwable) =
        checker.logActionWarn("ÉCHEC d'ouverture du sélecteur de fichiers : ${error.javaClass.simpleName}: ${error.message}")

    /** Intent qui ouvre « Téléchargements » ; l'écran le lance et appelle [onOpenFilesResult]. */
    fun openFilesIntent(): Intent = checker.openDownloadsIntent()

    fun onOpenFilesResult(error: Throwable?) {
        if (error == null) {
            checker.logAction("« Ouvrir mes fichiers » → application Téléchargements ouverte (l'utilisateur installe lui-même le fichier).")
            checker.dismiss("fichiers ouverts")
        } else {
            checker.logActionWarn("« Ouvrir mes fichiers » : ÉCHEC d'ouverture — ${error.javaClass.simpleName}: ${error.message}")
        }
    }

    fun onDismiss(reason: String) = checker.dismiss(reason)
}