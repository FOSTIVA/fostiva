package com.fostiva.app.viewmodel

import androidx.lifecycle.ViewModel
import com.fostiva.app.data.model.Song
import com.fostiva.app.deletion.DeleteLog
import com.fostiva.app.deletion.SongDeletionManager
import com.fostiva.app.i18n.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Fostiva — ViewModel de la suppression de fichiers audio.
 *
 * NOUVEAU FICHIER. Fin relais du [SongDeletionManager] (la logique vit dans le gestionnaire, comme pour
 * MetadataEditViewModel) ; il porte aussi la journalisation des gestes de l'interface.
 */
@HiltViewModel
class SongDeletionViewModel @Inject constructor(
    private val manager: SongDeletionManager,
    private val log: DeleteLog,
) : ViewModel() {

    val pending: StateFlow<SongDeletionManager.DeleteRequest?> = manager.pending
    val blocker: StateFlow<UiText?> = manager.blocker
    val grantRequest: StateFlow<SongDeletionManager.GrantRequest?> = manager.grantRequest
    val progress: StateFlow<SongDeletionManager.Progress?> = manager.progress
    val events: SharedFlow<UiText> = manager.events

    fun request(songs: List<Song>) = manager.request(songs)
    fun confirm() = manager.confirm()
    fun cancel() = manager.cancel()
    fun dismissBlocker() = manager.dismissBlocker()
    fun dismissProgress() = manager.dismissProgress()
    fun onGrantResult(granted: Boolean) = manager.onGrantResult(granted)
    fun onGrantError(t: Throwable) = manager.onGrantError(t)

    fun logUi(tag: String, message: String) = log.i(tag, message)
}