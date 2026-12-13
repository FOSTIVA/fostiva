package com.fostiva.app.share.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Écriture d'un titre reçu dans MediaStore (Music/Fostiva/Reçus) : fichier « en attente » jusqu'à vérification. */
@Singleton
class ReceivedFileWriter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: ShareLog,
) {
    class Pending(val uri: Uri, val out: OutputStream, val displayName: String)

    fun open(baseName: String, ext: String): Pending {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw ShareException(UiText.res(R.string.share_android_version_required), "API 29 requise (SDK ${Build.VERSION.SDK_INT})")
        }
        val clean = sanitize(baseName).ifBlank { "titre" }
        val extension = ext.lowercase().ifBlank { "mp3" }
        val displayName = "$clean.$extension"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeFor(extension))
            put(MediaStore.Audio.Media.RELATIVE_PATH, ShareConfig.RECEIVE_DIR)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = context.contentResolver.insert(collection, values)
            ?: throw ShareException(UiText.res(R.string.share_error_cannot_create_file), "MediaStore.insert a renvoyé null pour $displayName")
        val out = context.contentResolver.openOutputStream(uri, "w")
            ?: throw ShareException(UiText.res(R.string.share_error_cannot_write_file), "openOutputStream null pour $uri")
        log.i("WRITE", "fichier en attente créé: $displayName → $uri")
        return Pending(uri, out, displayName)
    }

    /** Finalise le fichier et renvoie son chemin réel (null si MediaStore ne le fournit pas). */
    fun commit(pending: Pending): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw ShareException(UiText.res(R.string.share_android_version_required), "API 29 requise (SDK ${Build.VERSION.SDK_INT})")
        }
        runCatching { pending.out.flush(); pending.out.close() }
        val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
        context.contentResolver.update(pending.uri, done, null, null)
        val path = context.contentResolver.query(pending.uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
        log.i("WRITE", "fichier finalisé: ${pending.displayName} chemin=$path")
        return path
    }

    fun abort(pending: Pending) {
        runCatching { pending.out.close() }
        runCatching { context.contentResolver.delete(pending.uri, null, null) }
        log.w("WRITE", "fichier en attente supprimé: ${pending.displayName}")
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(120)

    private fun mimeFor(ext: String): String = when (ext) {
        "mp3" -> "audio/mpeg"; "flac" -> "audio/flac"; "m4a", "aac" -> "audio/mp4"
        "ogg" -> "audio/ogg"; "opus" -> "audio/opus"; "wav" -> "audio/x-wav"; "wma" -> "audio/x-ms-wma"
        else -> "audio/*"
    }
}