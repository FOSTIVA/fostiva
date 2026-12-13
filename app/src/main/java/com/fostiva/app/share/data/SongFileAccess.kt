package com.fostiva.app.share.data

import android.content.Context
import android.net.Uri
import com.fostiva.app.data.entity.SongEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Ouverture en lecture d'un fichier audio de la bibliothèque (URI MediaStore d'abord, chemin ensuite) + SHA-256. */
@Singleton
class SongFileAccess @Inject constructor(@ApplicationContext private val context: Context) {

    fun open(song: SongEntity): InputStream {
        val viaUri = runCatching { context.contentResolver.openInputStream(Uri.parse(song.mediaStoreUri)) }.getOrNull()
        return viaUri ?: FileInputStream(File(song.filePath))
    }

    /** SHA-256 hexadécimal du fichier complet (bloquant : à appeler sur Dispatchers.IO). */
    fun sha256(song: SongEntity): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        open(song).use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return toHex(digest.digest())
    }

    companion object {
        fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}