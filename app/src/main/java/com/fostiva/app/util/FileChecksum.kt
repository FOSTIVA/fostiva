package com.fostiva.app.util

import timber.log.Timber
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Nombre d'octets lus pour le checksum (4 KB — suffisant pour détecter les édits de tags). */
private const val SAMPLE_SIZE_BYTES = 4 * 1024

/**
 * Fostiva — Utilitaire : Checksum de fichier
 *
 * Calcule un hash MD5 léger sur les **4 premiers KB** d'un fichier audio.
 * Lire l'intégralité d'un FLAC de 50 MB à chaque scan serait trop coûteux ;
 * les 4 premiers KB contiennent les en-têtes et tags ID3/FLAC, ce qui est
 * suffisant pour détecter une modification de métadonnées ou de contenu.
 *
 * Utilisé exclusivement par [ScanDiffEngine] pour comparer l'état actuel d'un
 * fichier avec la valeur stockée en base de données et décider si une mise à
 * jour (UPDATE) est nécessaire.
 *
 * Design : objet singleton sans état — toutes les fonctions sont pures.
 */
object FileChecksum {

    /**
     * Calcule le checksum MD5 sur les [SAMPLE_SIZE_BYTES] premiers octets du [file].
     *
     * @param file Fichier audio à analyser. Doit exister et être lisible.
     * @return Hash MD5 en hexadécimal minuscule (32 caractères),
     *         ou `null` si le fichier est inaccessible ou illisible.
     */
    fun md5(file: File): String? {
        if (!file.exists() || !file.canRead()) {
            Timber.w("FileChecksum — fichier inaccessible : ${file.path}")
            return null
        }

        return try {
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(SAMPLE_SIZE_BYTES)

            file.inputStream().use { stream ->
                val bytesRead = stream.read(buffer)
                if (bytesRead > 0) {
                    digest.update(buffer, 0, bytesRead)
                }
            }

            digest.digest().toHexString()
        } catch (e: IOException) {
            Timber.e(e, "FileChecksum — erreur de lecture : ${file.path}")
            null
        }
    }

    /**
     * Surcharge pratique acceptant un chemin en [String].
     *
     * @param path Chemin absolu vers le fichier audio.
     * @return Hash MD5 en hexadécimal minuscule, ou `null` en cas d'erreur.
     */
    fun md5(path: String): String? = md5(File(path))

    /**
     * Vérifie si le fichier a été modifié depuis le dernier scan en comparant
     * le checksum calculé avec la valeur persistée en base de données.
     *
     * @param file       Fichier à vérifier.
     * @param storedHash Hash MD5 stocké en DB (champ `checksum` de `SongEntity`).
     * @return `true` si le fichier est différent ou si le calcul a échoué.
     */
    fun hasChanged(file: File, storedHash: String?): Boolean {
        if (storedHash.isNullOrBlank()) return true
        val currentHash = md5(file) ?: return true
        return currentHash != storedHash
    }

    // ── Interne ───────────────────────────────────────────────────────

    /** Convertit un tableau d'octets en chaîne hexadécimale minuscule. */
    private fun ByteArray.toHexString(): String =
        joinToString(separator = "") { byte -> "%02x".format(byte) }
}
