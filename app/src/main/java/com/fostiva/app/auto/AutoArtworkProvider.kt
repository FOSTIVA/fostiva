package com.fostiva.app.auto

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.fostiva.app.audio.artworkFileOrNull
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.PlaylistRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.util.ArtworkFallbackGenerator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream

/**
 * Fostiva — Android Auto : POCHETTES servies par adresse content:// (au lieu de bitmaps envoyés dans chaque élément).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * La voiture (autre processus) charge elle-même l'image : l'envoi de bitmaps dans les listes saturait le canal de communication
 * Android (limite ~1 Mo par transaction) et ralentissait tout. Deux adresses :
 *  - content://<package>.autoart/song/<id> : pochette du morceau (fichier extrait), sinon pochette de SECOURS générée (mêmes dégradés
 *    que l'application, mise en cache) — jamais d'image vide ;
 *  - content://<package>.autoart/playlist/<id> : pochette de la playlist = celle de sa première piste illustrée.
 * SÉCURITÉ : le fournisseur est exporté (la voiture est un autre processus) ; il ne reçoit donc JAMAIS de chemin de fichier — uniquement
 * des identifiants numériques résolus dans la base de l'application — et ne peut servir que des pochettes. Lecture seule.
 * (Une première version acceptait un chemin dans l'adresse : supprimé, c'était une surface d'attaque inutile.)
 * Journal : catégorie AUTO (préfixe « Pochettes »).
 */
class AutoArtworkProvider : ContentProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun songRepository(): SongRepository
        fun playlistRepository(): PlaylistRepository
        fun artworkFallbackGenerator(): ArtworkFallbackGenerator
        fun autoLog(): AutoLog
    }

    override fun onCreate(): Boolean = true

    private fun entry(ctx: Context) = EntryPointAccessors.fromApplication(ctx.applicationContext, Entry::class.java)

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val ctx = context ?: return null
        val log = runCatching { entry(ctx).autoLog() }.getOrNull()
        val file: File? = try {
            when (uri.pathSegments.firstOrNull()) {
                "song" -> songFile(ctx, uri.lastPathSegment?.toLongOrNull())
                "playlist" -> playlistFile(ctx, uri.lastPathSegment?.toLongOrNull())
                else -> null
            }
        } catch (e: Exception) {
            log?.e("Pochettes", "résolution de $uri impossible", e)
            null
        }
        if (file == null || !file.isFile) {
            log?.w("Pochettes", "aucune image pour $uri")
            throw FileNotFoundException(uri.toString())
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun songFile(ctx: Context, id: Long?): File? {
        if (id == null) return null
        val song = runBlocking { entry(ctx).songRepository().getAllSongsByIdMap()[id] } ?: return null
        return fileFor(ctx, song)
    }

    /** Pochette d'une playlist : première piste qui a une vraie pochette, sinon pochette de secours de la première piste. */
    private fun playlistFile(ctx: Context, playlistId: Long?): File? {
        if (playlistId == null) return null
        val songs = runBlocking { entry(ctx).playlistRepository().getSongsForPlaylist(playlistId) }
        val song = songs.firstOrNull { it.artworkFileOrNull() != null } ?: songs.firstOrNull() ?: return null
        return fileFor(ctx, song)
    }

    private fun fileFor(ctx: Context, song: Song): File {
        song.artworkFileOrNull()?.let { return it }
        // Pochette de secours : générée une fois, puis relue depuis le cache.
        val e = entry(ctx)
        val out = File(File(ctx.cacheDir, "auto_art").apply { mkdirs() }, "fb_${song.id}.png")
        if (!out.isFile) {
            val bmp = e.artworkFallbackGenerator().generate(song, FALLBACK_SIZE)
            FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            e.autoLog().i("Pochettes", "pochette de secours générée pour « ${song.title} » (${out.length() / 1024} Ko)")
        }
        return out
    }

    override fun getType(uri: Uri): String = "image/*"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val FALLBACK_SIZE = 320
        private fun authority(ctx: Context) = "${ctx.packageName}.autoart"
        fun songUri(ctx: Context, songId: Long): Uri =
            Uri.Builder().scheme("content").authority(authority(ctx)).appendPath("song").appendPath(songId.toString()).build()
        fun playlistUri(ctx: Context, playlistId: Long): Uri =
            Uri.Builder().scheme("content").authority(authority(ctx)).appendPath("playlist").appendPath(playlistId.toString()).build()
    }
}