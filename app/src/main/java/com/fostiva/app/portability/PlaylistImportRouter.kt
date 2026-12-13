package com.fostiva.app.portability

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Réception d'une playlist depuis l'extérieur : « Ouvrir avec Fostiva » ou « Partager vers Fostiva »
 * sur un `.zip` (pack), `.m3u8` / `.m3u`, `.pls` ou `.xspf`.
 *
 * Même principe que [com.fostiva.app.share.intent.ShareIntentRouter] : appelé par MainActivity au lancement
 * et dans onNewIntent. Il ne fait QUE mémoriser la demande ; l'import réel n'a lieu qu'après confirmation de
 * l'utilisateur (un pack peut contenir plusieurs Go) dans PlaylistPortHost. Un ZIP qui n'est pas un pack Fostiva
 * est refusé proprement par l'import (message « pas un pack de playlist Fostiva »).
 */
@Singleton
class PlaylistImportRouter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: PlaylistPortLog,
) {
    data class Request(val uri: Uri, val name: String?)

    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    /** Renvoie true si l'intent portait un fichier de playlist (mémorisé en attente de confirmation). */
    fun handle(intent: Intent?): Boolean {
        if (intent == null) return false
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> streamExtra(intent)
            else -> null
        } ?: return false
        if (uri.scheme != "content" && uri.scheme != "file") return false

        val name = displayName(uri)
        log.ui("fichier reçu de l'extérieur (${intent.action}) : '$name' type=${intent.type} uri=$uri → en attente de confirmation")
        _pending.value = Request(uri, name)
        return true
    }

    fun consume() { _pending.value = null }

    @Suppress("DEPRECATION")
    private fun streamExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment
}