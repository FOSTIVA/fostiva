package com.fostiva.app.cast

import android.content.Context
import timber.log.Timber
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.data.model.SpeakerGroup
import com.google.gson.GsonBuilder
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — SpeakerStateCache v2
 *
 * CORRECTIONS v2 :
 *
 * 1. CACHE STALE (enceintes affichées hors réseau)
 *    Le cache était rechargé au démarrage et affiché tel quel, même hors Wi-Fi.
 *    Fix : on expose une méthode clearAll() appelée par CastRepository à chaque
 *    startDiscovery() pour forcer une redécouverte propre.
 *    Le cache reste utile comme backup après un réseau perdu en cours d'utilisation.
 *
 * 2. TIMESTAMP lastSeenAt
 *    Chaque Speaker a un lastSeenAt. On ne recharge que les speakers vus
 *    dans les dernières 24h — les anciennes enceintes de réseaux différents
 *    sont ignorées.
 */
@Singleton
class SpeakerStateCache @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val TAG  = "SpeakerStateCache"
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val cacheFile: File get() = File(context.filesDir, "speakers.json")

    suspend fun loadSpeakers(): List<Speaker> = withContext(Dispatchers.IO) {
        readCache()?.speakers
            // Filtrer les speakers vus il y a plus de 24h (autre réseau probable)
            ?.filter { System.currentTimeMillis() - it.lastSeenAt < 24 * 3_600_000L }
            ?: emptyList()
    }

    suspend fun loadGroups(): List<SpeakerGroup> = withContext(Dispatchers.IO) {
        readCache()?.groups ?: emptyList()
    }

    suspend fun saveSpeakers(speakers: List<Speaker>) = withContext(Dispatchers.IO) {
        val cur = readCache() ?: CachePayload()
        writeCache(cur.copy(speakers = speakers))
    }

    suspend fun saveGroups(groups: List<SpeakerGroup>) = withContext(Dispatchers.IO) {
        val cur = readCache() ?: CachePayload()
        writeCache(cur.copy(groups = groups))
    }

    suspend fun saveAll(speakers: List<Speaker>, groups: List<SpeakerGroup>) =
        withContext(Dispatchers.IO) { writeCache(CachePayload(speakers, groups)) }

    /**
     * Vide complètement le cache.
     * Appelé par CastRepository.startDiscovery() pour forcer une redécouverte propre.
     */
    suspend fun clearAll() = withContext(Dispatchers.IO) {
        if (cacheFile.exists()) cacheFile.delete()
        Timber.tag(TAG).d("Cache vidé")
    }

    private fun readCache(): CachePayload? {
        if (!cacheFile.exists()) return null
        return try {
            gson.fromJson(cacheFile.readText(Charsets.UTF_8), CachePayload::class.java)
        } catch (e: Exception) {
            Timber.tag(TAG).e("Lecture cache : ${e.message}")
            null
        }
    }

    private fun writeCache(payload: CachePayload) {
        try {
            cacheFile.writeText(gson.toJson(payload), Charsets.UTF_8)
            Timber.tag(TAG).d("Cache: ${payload.speakers.size} speakers, ${payload.groups.size} groupes")
        } catch (e: Exception) {
            Timber.tag(TAG).e("Écriture cache : ${e.message}")
        }
    }

    private data class CachePayload(
        val speakers: List<Speaker>      = emptyList(),
        val groups  : List<SpeakerGroup> = emptyList(),
    )
}