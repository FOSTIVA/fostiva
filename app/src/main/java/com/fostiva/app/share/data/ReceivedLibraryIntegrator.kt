package com.fostiva.app.share.data

import android.content.Context
import android.media.MediaScannerConnection
import com.fostiva.app.R
import com.fostiva.app.data.model.ScanResult
import com.fostiva.app.i18n.UiText
import com.fostiva.app.scanner.LibraryScanner
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.protocol.TrackCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

class ReceivedItem(val path: String, val sha256: String, val header: TrackCodec.Header)
class IntegrationResult(val added: Int, val featuresImported: Int, val djImported: Int, val notFound: Int)

/**
 * Fin de réception : indexation MediaStore des fichiers, UN SEUL scan de la bibliothèque, puis pour chaque
 * titre retrouvé par son chemin : écriture du hash et import des analyses IA.
 */
@Singleton
class ReceivedLibraryIntegrator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scanner: LibraryScanner,
    private val shareDao: ShareSongDao,
    private val importer: FeaturesImporter,
    private val log: ShareLog,
) {
    suspend fun integrate(items: List<ReceivedItem>, onStep: (UiText) -> Unit): IntegrationResult {
        if (items.isEmpty()) return IntegrationResult(0, 0, 0, 0)
        onStep(UiText.res(R.string.share_stage_indexing))
        scanFiles(items.map { it.path })
        onStep(UiText.res(R.string.share_stage_updating_library))
        awaitLibraryScan()

        // CORRECTIF de build : onStep attend un UiText (texte traduit, avec compteur « i/n »).
        log.i("INTEGRATE", "import des analyses : ${items.size} titre(s) reçu(s)")
        var added = 0; var features = 0; var dj = 0; var notFound = 0
        items.forEachIndexed { i, item ->
            onStep(UiText.res(R.string.share_stage_adding_analyses, i + 1, items.size))
            log.i("INTEGRATE", "analyses ${i + 1}/${items.size} : ${item.path}")
            val id = shareDao.idByPath(item.path)
            if (id == null) {
                notFound++
                log.w("INTEGRATE", "titre introuvable en base après scan: ${item.path} (dossier exclu des réglages ?)")
                return@forEachIndexed
            }
            added++
            shareDao.setHash(id, item.sha256)
            val r = importer.import(id, item.header.featuresJson, item.header.djJson)
            if (r.features) features++
            if (r.dj) dj++
        }
        log.i("INTEGRATE", "terminé: ajoutés=$added analyses=$features dj=$dj introuvables=$notFound")
        return IntegrationResult(added, features, dj, notFound)
    }

    private suspend fun scanFiles(paths: List<String>) = withContext(Dispatchers.IO) {
        val latch = CountDownLatch(paths.size)
        MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { path, uri ->
            log.i("INTEGRATE", "MediaScanner: $path → $uri")
            latch.countDown()
        }
        if (!latch.await(30, TimeUnit.SECONDS)) log.w("INTEGRATE", "MediaScanner: délai dépassé (${latch.count} fichier(s) sans retour)")
    }

    private suspend fun awaitLibraryScan() {
        val finished = withTimeoutOrNull(ShareConfig.SCAN_WAIT_TIMEOUT_MS) {
            while (scanner.isScanning) delay(250)
            var started = false
            // On s'abonne AVANT de lancer le scan (replay=1 : le dernier résultat ancien est rejoué, d'où le test « started »).
            val waiter = kotlinx.coroutines.coroutineScope {
                val job = async(start = CoroutineStart.UNDISPATCHED) {
                    scanner.scanResults.first { r ->
                        if (r is ScanResult.Started) { started = true; false }
                        else started && (r is ScanResult.Completed || r is ScanResult.Failed)
                    }
                }
                scanner.scan(force = true)
                job.await()
            }
            waiter
        }
        if (finished == null) log.w("INTEGRATE", "scan bibliothèque: délai dépassé, on continue")
        else log.i("INTEGRATE", "scan bibliothèque terminé: $finished")
    }
}