package com.fostiva.app.audio

import com.fostiva.app.data.model.Song
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.session.SessionWindowTracker
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Prépare la REPRISE de la lecture quand on appuie sur ▶ alors que rien n'est chargé
 * (widget, bouton ▶ de la page Lecture ou du mini-lecteur).
 *
 * Ordre de décision (voir Préférences › Reprise de la lecture) :
 *  1. « Mémoriser le dernier morceau » activé ET un morceau mémorisé existe encore (non supprimé, non manquant)
 *     → on le reprend à sa position, au sein de la bibliothèque ;
 *  2. sinon un morceau FAVORI au hasard (la file est alors la liste des favoris) ;
 *  3. sinon un morceau de la bibliothèque au hasard.
 *
 * Aux étapes 2 et 3, le tirage évite les morceaux déjà lancés dans la séance d'écoute en cours (règle « aucune
 * répétition dans la séance ») ; si tous l'ont été, on retombe sur l'ensemble (les plus anciens sont réautorisés).
 *
 * Le mode d'écoute (Linéaire / Shuffle / DJ IA) n'est PAS décidé ici : il est déjà celui du lecteur (restauré au
 * lancement si « Mémoriser le mode d'écoute » est activé). Rien n'est chargé au lancement de l'application : le
 * morceau mémorisé n'influence donc le DJ IA que si l'utilisateur appuie sur ▶.
 */
@Singleton
class PlaybackResumePlanner @Inject constructor(
    private val userPreferences: UserPreferences,
    private val songRepository: SongRepository,
    private val sessionTracker: SessionWindowTracker,
    private val logger: DjLogger,
) {
    enum class Source(val label: String) {
        MEMORIZED_SONG("dernier morceau mémorisé"),
        RANDOM_FAVORITE("favori au hasard"),
        RANDOM_LIBRARY("morceau de la bibliothèque au hasard"),
    }

    /** [songs] = file à charger ; [startIndex] = morceau à lancer ; [positionMs] = position de reprise (0 = début). */
    data class Plan(val songs: List<Song>, val startIndex: Int, val positionMs: Long, val source: Source)

    /** @return null si la bibliothèque ne contient aucun morceau lisible. */
    suspend fun buildPlan(): Plan? = withContext(Dispatchers.IO) {
        val library = songRepository.observeAllSongs().first().filter { !it.isMissing }
        if (library.isEmpty()) {
            logger.logWarn(DjLogger.Category.PLAYBACK, "Reprise ▶ : bibliothèque vide — rien à lancer")
            return@withContext null
        }

        // 1) Dernier morceau mémorisé
        if (userPreferences.rememberLastSong.first()) {
            val id = userPreferences.lastSongId.first()
            val song = if (id > 0) library.firstOrNull { it.id == id } else null
            if (song != null) {
                val position = userPreferences.lastPositionMs.first().coerceAtLeast(0L)
                logger.log(
                    DjLogger.Category.PLAYBACK,
                    "Reprise ▶ : dernier morceau mémorisé song=${song.id} '${song.title}' à ${position}ms (bibliothèque de ${library.size} morceaux)",
                )
                return@withContext Plan(library, library.indexOfFirst { it.id == song.id }, position, Source.MEMORIZED_SONG)
            }
            logger.log(
                DjLogger.Category.PLAYBACK,
                "Reprise ▶ : réglage activé mais " + (if (id > 0) "le morceau mémorisé ($id) n'existe plus ou est manquant" else "aucun morceau mémorisé") + " — tirage au hasard",
            )
        } else {
            logger.log(DjLogger.Category.PLAYBACK, "Reprise ▶ : mémorisation du dernier morceau désactivée — tirage au hasard")
        }

        // 2) Favori au hasard, sinon 3) bibliothèque au hasard — en évitant les morceaux déjà écoutés dans la séance
        val alreadyPlayed = sessionTracker.sessionPlayed().toSet()
        val favorites = songRepository.observeFavorites().first().filter { !it.isMissing }
        pick(favorites, alreadyPlayed)?.let { (song, fresh) ->
            logger.log(
                DjLogger.Category.PLAYBACK,
                "Reprise ▶ : favori au hasard song=${song.id} '${song.title}' (${favorites.size} favoris, " +
                        (if (fresh) "pas encore écouté dans la séance" else "tous déjà écoutés dans la séance : réautorisés") + ")",
            )
            return@withContext Plan(favorites, favorites.indexOfFirst { it.id == song.id }, 0L, Source.RANDOM_FAVORITE)
        }
        val (song, fresh) = pick(library, alreadyPlayed)!!
        logger.log(
            DjLogger.Category.PLAYBACK,
            "Reprise ▶ : aucun favori — morceau au hasard song=${song.id} '${song.title}' (${library.size} morceaux, " +
                    (if (fresh) "pas encore écouté dans la séance" else "tous déjà écoutés dans la séance : réautorisés") + ")",
        )
        Plan(library, library.indexOfFirst { it.id == song.id }, 0L, Source.RANDOM_LIBRARY)
    }

    /** Tire un morceau hors séance si possible ; [Pair.second] = vrai s'il n'a pas encore été écouté dans la séance. */
    private fun pick(songs: List<Song>, alreadyPlayed: Set<Long>): Pair<Song, Boolean>? {
        if (songs.isEmpty()) return null
        val fresh = songs.filter { it.id !in alreadyPlayed }
        return if (fresh.isNotEmpty()) fresh.random() to true else songs.random() to false
    }
}