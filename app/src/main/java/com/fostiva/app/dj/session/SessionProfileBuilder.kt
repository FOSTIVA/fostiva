package com.fostiva.app.dj.session

import com.fostiva.app.dj.analysis.MetadataFallback
import com.fostiva.app.dj.analysis.MoodThemeTags
import com.fostiva.app.dj.data.entity.DjSongFeaturesEntity
import com.fostiva.app.dj.data.repository.DjFeaturesRepository
import com.fostiva.app.dj.util.DjLogger
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : construit le [SessionProfile] (moyenne roulante) à partir de la base (NOUVEAU).
 *
 * Les caractéristiques de chaque morceau (embedding EffNet 1280 floats en JSON, tags mood…) sont
 * décodées UNE fois puis gardées en mémoire (cache LRU de [CACHE_MAX] morceaux ≈ 5 Mo) : une
 * prédiction compare des centaines de candidats, et le planificateur reconstruit le profil à
 * chaque pas simulé — sans ce cache, chaque prédiction reparserait des centaines de JSON.
 */
@Singleton
class SessionProfileBuilder @Inject constructor(
    private val featuresRepository: DjFeaturesRepository,
    private val logger: DjLogger,
) {
    private val gson = Gson()
    private val lock = Any()
    private val cache = object : LinkedHashMap<Long, ParsedFeatures?>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ParsedFeatures?>?): Boolean = size > CACHE_MAX
    }

    companion object {
        private const val CACHE_MAX = 900
        private const val QUERY_CHUNK = 400 // limite SQLite : 999 variables
    }

    /** Caractéristiques décodées de [ids] (les morceaux sans analyse DJ sont absents du résultat). */
    suspend fun parsedFor(ids: Collection<Long>): Map<Long, ParsedFeatures> {
        val result = HashMap<Long, ParsedFeatures>()
        val missing = ArrayList<Long>()
        synchronized(lock) {
            for (id in ids.distinct()) {
                if (cache.containsKey(id)) cache[id]?.let { result[id] = it } else missing.add(id)
            }
        }
        if (missing.isNotEmpty()) {
            val t0 = System.currentTimeMillis()
            val loaded = HashMap<Long, DjSongFeaturesEntity>()
            for (chunk in missing.chunked(QUERY_CHUNK)) {
                featuresRepository.getBySongIds(chunk).forEach { loaded[it.songId] = it }
            }
            synchronized(lock) {
                for (id in missing) {
                    val parsed = loaded[id]?.let { parse(it) }
                    cache[id] = parsed // null mis en cache aussi : évite de re-interroger un morceau jamais analysé
                    if (parsed != null) result[id] = parsed
                }
            }
            logger.log(
                DjLogger.Category.RANKING,
                "  features décodées : ${missing.size} manquantes → ${loaded.size} trouvées en base, " +
                        "${missing.size - loaded.size} sans analyse DJ, en ${System.currentTimeMillis() - t0}ms (cache=${cache.size})",
            )
        }
        return result
    }

    /**
     * Profil des [windowIds] (derniers morceaux, ordre chronologique, doublons comptés) mélangé au contexte de la séance entière
     * [contextIds] (⊇ [windowIds], voir [SessionProfiles.aggregateWithContext]). Sans [contextIds] : profil des derniers morceaux seul.
     */
    suspend fun build(windowIds: List<Long>, contextIds: List<Long> = windowIds): SessionProfile {
        val feats = parsedFor(contextIds + windowIds)
        return SessionProfiles.aggregateWithContext(windowIds, contextIds, feats)
    }

    private fun parse(e: DjSongFeaturesEntity): ParsedFeatures {
        val embedding = e.effnetEmbeddingJson?.let {
            runCatching { gson.fromJson(it, FloatArray::class.java) }.getOrNull()
        }?.takeIf { it.isNotEmpty() }?.let { SessionProfiles.normalize(it) }
        val mood = MoodThemeTags.parse(e.moodThemeJson)
        // Mêmes définitions que WorldModelUpdater (cohérence énergie/valence avec le reste du DJ IA).
        val energy = e.danceability
            ?: MoodThemeTags.energyProxy(mood).takeIf { mood.isNotEmpty() }
            ?: MetadataFallback.NEUTRAL_SIMILARITY
        val valence = MoodThemeTags.valenceProxy(mood).takeIf { mood.isNotEmpty() } ?: MetadataFallback.NEUTRAL_SIMILARITY
        // v3 : instruments Jamendo (voix, basse, batterie…) et tonalité — utilisés pour la « mixabilité » (voir SessionProfiles).
        val instruments = MoodThemeTags.parse(e.instrumentJson)
        return ParsedFeatures(
            e.songId, embedding, mood, e.danceability, e.bpm, energy, valence, e.discogsTopStyle,
            instruments = instruments, key = e.musicalKey, mode = e.musicalMode,
        )
    }
}