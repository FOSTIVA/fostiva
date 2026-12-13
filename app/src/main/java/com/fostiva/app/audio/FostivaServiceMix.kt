package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.data.model.MixMode
import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.transition.MixAvailability
import com.fostiva.app.dj.transition.MixLoadGate
import com.fostiva.app.dj.transition.MixStatus
import com.fostiva.app.dj.transition.PreparedTransition
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Fostiva — Service de lecture : moteur de mixage entre les morceaux (F-Mix) et fondu classique.
 *
 * DÉCOUPAGE de FostivaMediaService : code déplacé À L'IDENTIQUE en fonctions d'extension de [FostivaMediaService]
 * (l'état — liens de mix, couture, drapeaux — reste dans la classe du service, champs `internal`).
 *  - [MixLink] : une transition préparée entre deux morceaux ;
 *  - choix / préparation / armement / validation / abandon d'un mix, passage d'un morceau à l'autre ;
 *  - suivi de la « couture » (durée réellement jouée d'un extrait) et seek dans un contexte de mix ;
 *  - observation du réglage « Mixage entre les morceaux ».
 *
 * CORRECTIF (journal du 05/11, « F-Mix repart sur le morceau précédent ») : [MixLink.mixId] était écrit
 * `"$FostivaMediaService.MIX_ID_PREFIX…"` — sans accolades, Kotlin n'interpole que `$FostivaMediaService` (le companion)
 * puis écrit « .MIX_ID_PREFIX » tel quel. L'id du pont ne commençait donc plus par « mix: » : le service ne reconnaissait
 * jamais le pont (pas de « ENTRÉE DANS LE MIX », B jamais promu morceau courant dans la file), si bien qu'à la fin de la
 * reprise de B le lecteur enchaînait sur B rejoué en entier (« boucle ») avec des infos affichées en retard.
 * Corrigé par `${FostivaMediaService.MIX_ID_PREFIX}` + une alerte de journal si un id de pont est malformé.
 */

/** Un enchaînement mixé A→B : l'élément « pont » est identifié par [mixId] (mediaId du pont). */
@OptIn(UnstableApi::class)
internal class MixLink(val songA: Song, val songB: Song, val prepared: PreparedTransition) {
    val mixId: String get() = "${FostivaMediaService.MIX_ID_PREFIX}${songA.id}:${songB.id}"
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.mixLog(msg: String) = djLogger.log(com.fostiva.app.dj.util.DjLogger.Category.TRANSITION, msg)

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.mixWarn(msg: String) = djLogger.logWarn(com.fostiva.app.dj.util.DjLogger.Category.TRANSITION, msg)

/** F-Mix actif : réglage = F-Mix, moteur autorisé et appareil jugé capable (garde). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.fmixActive(): Boolean = DjModelConstants.MIX_ENGINE_ENABLED && mixModePref == MixMode.FMIX && mixGuard.isAvailable()

/** Un enchaînement vers un morceau de cette provenance relève-t-il du F-Mix ? Uniquement en mode DJ IA (morceaux DJ ou file manuelle). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.fmixAllowedFor(source: QueueManager.UpcomingSource?): Boolean =
    fmixActive() && djPlaybackController.isActive.value &&
            (source == QueueManager.UpcomingSource.SMART || source == QueueManager.UpcomingSource.MANUAL)

/** Élément sur le fichier d'ORIGINE (lecture simple, seek de l'utilisateur hors mix). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.segmentItem(song: Song, startMs: Long, endMs: Long?): MediaItem {
    val b = MediaItem.Builder().setUri(resolveUri(song)).setMediaId(song.id.toString()).setMediaMetadata(song.toNotificationMetadata())
    if (startMs > 0L || endMs != null) {
        val c = MediaItem.ClippingConfiguration.Builder()
        if (startMs > 0L) c.setStartPositionMs(startMs)
        if (endMs != null) c.setEndPositionMs(endMs)
        b.setClippingConfiguration(c.build())
    }
    return b.build()
}

/** Élément sur le WAV PCM du cache F-Mix : les temps sont exacts, [startMs]/[endMs] sont des multiples de 100 ms. */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.pcmSegmentItem(song: Song, file: java.io.File, startMs: Long, endMs: Long?): MediaItem {
    // Les WAV du cache n'ont AUCUN tag : sans ces métadonnées, la notification serait vide pendant tout un mix.
    val b = MediaItem.Builder().setUri(android.net.Uri.fromFile(file)).setMediaId(song.id.toString()).setMediaMetadata(song.toNotificationMetadata())
    if (startMs > 0L || endMs != null) {
        val c = MediaItem.ClippingConfiguration.Builder()
        if (startMs > 0L) c.setStartPositionMs(startMs)
        if (endMs != null) c.setEndPositionMs(endMs)
        b.setClippingConfiguration(c.build())
    }
    return b.build()
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.mixItem(link: MixLink): MediaItem {
    val id = link.mixId
    // Garde-fou : un pont dont l'id ne porte pas le préfixe ne serait jamais reconnu (voir CORRECTIF en tête de fichier).
    if (!id.startsWith(FostivaMediaService.MIX_ID_PREFIX)) mixWarn("id de pont malformé « $id » (préfixe « ${FostivaMediaService.MIX_ID_PREFIX} » attendu) — le pont ${link.songA.id}→${link.songB.id} ne serait pas reconnu")
    // Le pont porte le morceau B : le morceau « logique » (file, stats, widget, notification) bascule de A à B à son entrée.
    return MediaItem.Builder().setUri(android.net.Uri.fromFile(link.prepared.bridgeFile)).setMediaId(id).setMediaMetadata(link.songB.toNotificationMetadata()).build()
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.resetMixState() {
    armedLink = null; queuedLink = null; pendingTail = false; mismatchTicks = 0; mixLinks.clear(); bridgeInUse = null
}

/** Suit les réglages « Transitions » et la disponibilité de F-Mix (garde appareil). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.startMixPreferenceObserver() {
    mainScope.launch {
        userPreferences.mixMode
            .distinctUntilChanged()
            .collect { mode ->
                val prev = mixModePref
                mixModePref = mode
                mixLog("réglage « Transitions » = ${mode.label} (avant : ${prev.label})")
                if (mode == MixMode.FMIX && prev != MixMode.FMIX) mixGuard.clearSuspension()
                if (mode != MixMode.FMIX) {
                    abandonArmedLink("F-Mix quitté dans les réglages")
                    transitionManager.discardPending("F-Mix quitté dans les réglages")
                    cleanCacheKeepingPlaylist("F-Mix quitté dans les réglages")
                }
                if (mode == MixMode.OFF) classicFader.cancelAll(restore = true, reason = "transitions désactivées")
                lastPrepareKey = null
            }
    }
    mainScope.launch {
        userPreferences.fmixIntensity
            .distinctUntilChanged()
            .collect { i ->
                val prev = fmixIntensity
                fmixIntensity = i
                mixLog("intensité F-Mix = ${i.label} (avant : ${prev.label})")
                if (prev != i && mixModePref == MixMode.FMIX) {
                    // Les ponts déjà préparés l'ont été avec l'ancienne intensité : on les refait (le morceau en cours et les ponts armés restent).
                    transitionManager.discardPending("intensité F-Mix modifiée")
                    cleanCacheKeepingPlaylist("intensité F-Mix modifiée")
                }
                lastPrepareKey = null
            }
    }
    mainScope.launch {
        mixGuard.availability.collect { av ->
            if (av is MixAvailability.Unavailable) {
                mixLog("F-Mix indisponible : ${av.reason}")
                if (mixModePref == MixMode.FMIX) {
                    // CORRECTIF (audit des préférences) : on NE réécrit PLUS le réglage. Avant, une suspension passagère
                    // (décodage lent, transitions non prêtes, stockage bas au lancement…) remplaçait définitivement le choix
                    // « F-Mix » par « Fondu classique » dans le DataStore. Le choix de l'utilisateur est conservé : en attendant,
                    // pickMixFor() retombe tout seul sur le fondu classique tant que la garde dit « indisponible ».
                    mixWarn(
                        "F-Mix reste SÉLECTIONNÉ dans les réglages (choix de l'utilisateur conservé) ; repli temporaire sur le " +
                                "« Fondu classique » tant qu'il est indisponible (${if (av.permanent) "définitif sur cet appareil" else "suspension réessayable"})",
                    )
                    abandonArmedLink("F-Mix indisponible")
                    transitionManager.discardPending("F-Mix indisponible")
                }
            } else if (av is MixAvailability.Available && mixModePref == MixMode.FMIX) {
                mixLog("F-Mix de nouveau disponible : les ponts reprennent à la prochaine préparation")
                lastPrepareKey = null
            }
        }
    }
}

/** Supprime les WAV et ponts inutiles en protégeant tout ce que la playlist actuelle du lecteur référence encore. */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.cleanCacheKeepingPlaylist(reason: String) {
    val keep = playlistWavIds() + linkSongIds()
    transitionManager.updateWindow(keep, linkKeys(), reason)
    lastProtectedIds = keep
    windowOpen = false
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.playlistWavIds(): Set<Long> {
    val ids = HashSet<Long>()
    for (i in 0 until player.mediaItemCount) {
        val it = player.getMediaItemAt(i)
        val uri = it.localConfiguration?.uri ?: continue
        if (uri.scheme == "file" && uri.path?.contains("/${DjModelConstants.MIX_CACHE_DIR}/") == true) it.mediaId.toLongOrNull()?.let(ids::add)
    }
    return ids
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.activeLinks(): List<MixLink> = listOfNotNull(armedLink, queuedLink, bridgeInUse)

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.linkKeys(): Set<String> = activeLinks().map { transitionManager.pairKey(it.songA.id, it.songB.id) }.toSet()

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.linkSongIds(): Set<Long> = activeLinks().flatMap { listOf(it.songA.id, it.songB.id) }.toSet()

/** Un pont prêt pour [song] → suivant de la file ? (null = fondu classique, raison journalisée). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.pickMixFor(song: Song): MixLink? {
    if (!DjModelConstants.MIX_ENGINE_ENABLED) return null
    if (mixModePref != MixMode.FMIX) { mixLog("pas de mix pour ${song.id} : mode « ${mixModePref.label} »"); return null }
    if (!mixGuard.isAvailable()) { mixLog("pas de mix pour ${song.id} : F-Mix indisponible sur cet appareil"); return null }
    if (castActive()) { mixLog("pas de mix pour ${song.id} : diffusion Sonos/UPnP active (mix désactivé en cast)"); return null }
    if (queueManager.currentRepeatMode != RepeatMode.OFF) { mixLog("pas de mix pour ${song.id} : mode répétition actif"); return null }
    val upcoming = queueManager.peekUpcomingDetailed(1).firstOrNull()
    val next = upcoming?.song
    if (next == null || next.id == song.id) { mixLog("pas de mix pour ${song.id} : aucun morceau suivant prévu"); return null }
    if (!djPlaybackController.isActive.value) { mixLog("pas de mix ${song.id}→${next.id} : F-Mix est réservé au mode DJ IA — fondu classique"); return null }
    if (!fmixAllowedFor(upcoming.source)) {
        mixLog("pas de mix ${song.id}→${next.id} : suite automatique (${upcoming.source}) — fondu classique")
        return null
    }
    val status = transitionManager.status(song.id, next.id)
    val prepared = transitionManager.consume(song.id, next.id)
    val label = "${song.id}→${next.id}"
    if (prepared == null) {
        if (status == MixStatus.PENDING) mixGuard.recordTransitionOutcome(false, label)
        mixLog("pas de mix $label : pont non disponible (état=$status${transitionManager.failureReason(song.id, next.id).let { if (it.isBlank()) "" else ", $it" }}) — fondu classique")
        return null
    }
    mixGuard.recordTransitionOutcome(true, label)
    return MixLink(song, next, prepared)
}

/**
 * Met à jour la fenêtre du cache (morceau en cours, ponts armés, à venir) puis demande, en arrière-plan, la préparation de
 * l'enchaînement (suivant → suivant+1) dès que ces deux morceaux sont connus.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.maybePrepareUpcoming() {
    if (!DjModelConstants.MIX_ENGINE_ENABLED) return
    val eligible = fmixActive() && djPlaybackController.isActive.value && !castActive() && queueManager.currentRepeatMode == RepeatMode.OFF
    val protectedNow = playlistWavIds() + linkSongIds()
    if (!eligible) {
        if (windowOpen || protectedNow != lastProtectedIds) { cleanCacheKeepingPlaylist("F-Mix non applicable pour le moment") }
        return
    }
    val up = queueManager.peekUpcomingDetailed(2)
    val keep = HashSet(protectedNow)
    queueManager.currentSong?.id?.let(keep::add)
    up.forEach { keep.add(it.song.id) }
    val valid = HashSet(linkKeys())
    val pairable = up.size >= 2 && up[0].song.id != up[1].song.id && fmixAllowedFor(up[1].source)
    if (pairable) valid.add(transitionManager.pairKey(up[0].song.id, up[1].song.id))
    transitionManager.updateWindow(keep, valid, "fenêtre du cache mise à jour")
    windowOpen = true
    lastProtectedIds = protectedNow
    // Une préparation décode/calcule pendant ~10–40 s : pas juste après un changement de morceau (le lecteur prépare l'élément suivant).
    if (android.os.SystemClock.elapsedRealtime() - lastTrackChangeAtMs < DjModelConstants.MIX_RENDER_QUIET_MS) return
    if (!pairable) return
    val key = "${up[0].song.id}>${up[1].song.id}|${fmixIntensity.name}"
    if (key == lastPrepareKey) return
    lastPrepareKey = key
    transitionManager.requestPrepare(up[0].song, up[1].song, fmixIntensity)
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.maintainMix() {
    try {
        maybePrepareUpcoming()
        validateArmedLink()
        attachTailIfReady()
        updateLoadGate()
        classicTick()
    } catch (e: Exception) {
        djLogger.logError(com.fostiva.app.dj.util.DjLogger.Category.TRANSITION, "maintainMix a échoué", e)
    }
}

/** « Zone sacrée » : le CPU doit rester libre pour la lecture autour de la coupe, du pont et juste après (voir MixLoadGate). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.updateLoadGate() {
    val item = player.currentMediaItem
    val link = armedLink
    val why: String? = when {
        item != null && item.mediaId.startsWith(FostivaMediaService.MIX_ID_PREFIX) -> "pont en cours de lecture"
        link != null && item != null && item.mediaId == link.songA.id.toString() &&
                link.prepared.cutAMs - player.currentPosition <= DjModelConstants.MIX_HOT_BEFORE_CUT_MS -> "coupe de ${link.songA.id} dans ${(link.prepared.cutAMs - player.currentPosition) / 1000}s"
        android.os.SystemClock.elapsedRealtime() - lastBridgeExitAtMs < DjModelConstants.MIX_HOT_AFTER_BRIDGE_MS && lastBridgeExitAtMs > 0L -> "sortie de pont récente"
        else -> null
    }
    if (MixLoadGate.setHot(why != null, why ?: "zone calme")) {
        mixLog("ZONE SACRÉE ${if (why != null) "ENTRÉE ($why) — travaux de fond en pause" else "TERMINÉE — travaux de fond autorisés"}")
    }
}

/**
 * Fondu classique en fin naturelle : la rampe de sortie est lancée quand il reste ≤ CLASSIC_FADE_OUT_MS (+ marge de tick) ;
 * elle est pilotée par la position réelle (voir ClassicFader). Pas de rampe si un pont est armé, sous un pont, en répétition d'un
 * morceau, en fin de file, pendant un cast ou pendant le fondu du minuteur de sommeil. Rétablit aussi le volume si besoin.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.classicTick() {
    val item = player.currentMediaItem ?: return
    val fadeBlocked = mixModePref == MixMode.OFF || castActive() || fadeJob != null
    val inBridge = item.mediaId.startsWith(FostivaMediaService.MIX_ID_PREFIX)
    val eligible = !fadeBlocked && !inBridge && armedLink == null && queueManager.hasNext &&
            queueManager.currentRepeatMode != RepeatMode.ONE && player.isPlaying
    val durMs = player.duration
    val remaining = if (durMs > 0L) durMs - player.currentPosition else logicalDurationMs() - logicalPositionMs()
    val fadeMs = DjModelConstants.CLASSIC_FADE_OUT_MS
    if (eligible && durMs > fadeMs * 2 && remaining <= fadeMs + 700L) {
        classicFader.ensureNaturalFadeOut(
            remainingMs = { val d = player.duration; if (d > 0L) d - player.currentPosition else logicalDurationMs() - logicalPositionMs() },
            isPlaying = { player.isPlaying }, fadeMs = fadeMs,
            tag = "« ${queueManager.currentSong?.title ?: "?"} »",
        )
    } else if (!classicFader.isBusy && !fadeBlocked && fadeJob == null && !castActive() && player.volume < 0.999f) {
        // Garde-fou : plus aucune rampe en cours mais le volume est resté bas (pause pendant une rampe puis retour en arrière…).
        player.volume = 1f
        djLogger.log(com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK, "FONDU classique : volume rétabli à 1 (aucune rampe en cours)")
    }
}

/** Le pont à venir suppose que le suivant reste B : sinon on abandonne proprement (A continue jusqu'au bout). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.validateArmedLink() {
    val link = armedLink ?: return
    val reason: String? = when {
        !fmixActive() -> "F-Mix désactivé (réglage ou garde appareil)"
        !djPlaybackController.isActive.value -> "mode DJ IA quitté"
        castActive() -> "diffusion Sonos/UPnP démarrée"
        queueManager.currentRepeatMode != RepeatMode.OFF -> "mode répétition modifié"
        queueManager.currentSong?.id != link.songA.id -> "morceau courant modifié"
        else -> {
            val upNext = queueManager.peekUpcomingDetailed(1).firstOrNull()
            val next = upNext?.song?.id
            if (next != link.songB.id) {
                mismatchTicks++
                if (mismatchTicks >= 3) "morceau suivant modifié (${next ?: "∅"} au lieu de ${link.songB.id})" else null
            } else if (!fmixAllowedFor(upNext?.source)) {
                "enchaînement devenu automatique (${upNext?.source}) — mode de lecture modifié"
            } else { mismatchTicks = 0; null }
        }
    }
    if (reason != null) abandonArmedLink(reason)
}

/**
 * Retire le pont (et ce qui suit) et reprend A à son point de coupe jusqu'à sa vraie fin : raccord exact (même WAV, coupe sur la
 * grille de 100 ms). Sans effet si le pont a déjà commencé. La transition retombe alors sur le fondu classique.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.abandonArmedLink(reason: String) {
    val link = armedLink ?: return
    val idx = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == link.mixId }
    if (idx == null) { armedLink = null; return }
    if (player.currentMediaItemIndex >= idx) return
    mixLog("MIX ABANDONNÉ ${link.songA.id}→${link.songB.id} : $reason — A reprend à ${link.prepared.cutAMs}ms (WAV exact) jusqu'à sa fin")
    player.removeMediaItems(idx, player.mediaItemCount)
    player.addMediaItem(pcmSegmentItem(link.songA, link.prepared.fileA, link.prepared.cutAMs, null))
    mixLinks.remove(link.mixId)
    queuedLink?.let { mixLinks.remove(it.mixId) }
    armedLink = null; queuedLink = null; pendingTail = false; mismatchTicks = 0
}

/** Ajoute le segment de B après le pont dès que l'éventuel pont B→suivant est prêt (ou définitivement indisponible). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.attachTailIfReady() {
    if (!pendingTail) return
    val link = armedLink ?: return
    val up = queueManager.peekUpcomingDetailed(2)
    if (up.isEmpty() || up[0].song.id != link.songB.id) return
    if (up.size >= 2 && !fmixAllowedFor(up[1].source)) { attachTail(link, null, forced = false); return } // pas de mix derrière B
    if (up.size < 2) return
    when (transitionManager.status(link.songB.id, up[1].song.id)) {
        MixStatus.READY, MixStatus.FAILED -> attachTail(link, up[1].song, forced = false)
        else -> Unit
    }
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.attachTail(link: MixLink, next: Song?, forced: Boolean) {
    val chained = if (next != null && next.id != link.songB.id) transitionManager.consume(link.songB.id, next.id) else null
    val tailLink = if (chained != null && next != null) MixLink(link.songB, next, chained) else null
    player.addMediaItem(pcmSegmentItem(link.songB, link.prepared.fileB, link.prepared.resumeBMs, tailLink?.prepared?.cutAMs))
    if (tailLink != null) {
        player.addMediaItem(mixItem(tailLink))
        mixLinks[tailLink.mixId] = tailLink
    }
    queuedLink = tailLink
    pendingTail = false
    mixLog(
        "reprise de B=${link.songB.id} ajoutée à la playlist (WAV exact, début ${link.prepared.resumeBMs}ms" +
                (tailLink?.let { ", coupée à ${it.prepared.cutAMs}ms pour enchaîner un MIX vers ${it.songB.id}" } ?: ", jusqu'à la fin — pas de mix derrière") +
                (if (forced) ", AJOUT TARDIF à l'entrée du pont" else "") + ")",
    )
}

/** Le lecteur vient d'entrer dans le pont : A est terminé, B devient le morceau logique (file, stats, widget). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.advanceThroughMix(link: MixLink) {
    val a = link.songA
    val b = link.songB
    val p = link.prepared
    mixLog("ENTRÉE DANS LE MIX ${a.id}→${b.id} (${p.mode.name}, pont ${p.bridgeMs}ms dont mix ${p.mixMs}ms) — A clôturé, B devient le morceau courant")
    closeCurrentTrack(positionMs = a.durationMs, naturalEnd = true)
    val previousId = lastClosedSongId
    if (queueManager.peekNext()?.id != b.id) {
        mixWarn("la file a changé pendant le mix (suivant=${queueManager.peekNext()?.id}) — B (déjà audible) est rétabli en tête de file")
        queueManager.playNext(b)
    }
    val advanced = queueManager.next()
    if (advanced == null) { mixWarn("file vide à l'entrée du mix — suivi inchangé"); return }
    lastTrackChangeAtMs = android.os.SystemClock.elapsedRealtime()
    bridgeInUse = link
    openTrack(advanced.id, advanced.durationMs)
    djPlaybackController.onSongStarted(advanced.id, previousSongId = if (learnSequences) previousId else null, fromManualQueue = false)
    castBridge.onSongChanged(advanced)
    broadcastTrackChanged(advanced)
    startHistoryJob(advanced)
    if (pendingTail) {
        val nextUp = queueManager.peekUpcomingDetailed(1).firstOrNull()
        attachTail(link, nextUp?.takeIf { fmixAllowedFor(it.source) }?.song, forced = true)
    }
    armedLink = queuedLink
    queuedLink = null
    pendingTail = armedLink != null
    mismatchTicks = 0
    lastPrepareKey = null
}

/** Sortie du pont (le lecteur passe à la reprise de B) : le fichier du pont n'est plus nécessaire. */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.onBridgeExited() {
    val link = bridgeInUse ?: return
    bridgeInUse = null
    lastBridgeExitAtMs = android.os.SystemClock.elapsedRealtime()
    releaseBridge(link)
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.releaseBridge(link: MixLink) {
    mixLog("SORTIE DU PONT ${link.songA.id}→${link.songB.id} — reprise de B sur son WAV à ${link.prepared.resumeBMs}ms")
    transitionManager.release(link.songA.id, link.songB.id, "pont terminé")
    mixLinks.remove(link.mixId)
}

// ── Horloge de raccord : MESURE de ce qui est réellement joué ───────────────────────────
// Le log ne montrait jusqu'ici que le plan. Ici : temps de lecture effectif de chaque élément (pauses exclues) comparé à sa durée
// attendue (coupe / pont / reprise). Un écart > ~60 ms signale un raccord imparfait ; seek / chargement manuel invalident la mesure.

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.expectedLengthMs(item: MediaItem?): Long {
    if (item == null) return -1L
    if (item.mediaId.startsWith(FostivaMediaService.MIX_ID_PREFIX)) return mixLinks[item.mediaId]?.prepared?.bridgeMs ?: -1L
    val c = item.clippingConfiguration
    return if (c.endPositionMs != C.TIME_END_OF_SOURCE) c.endPositionMs - c.startPositionMs else -1L
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.seamDescribe(item: MediaItem?): String = when {
    item == null -> "∅"
    item.mediaId.startsWith(FostivaMediaService.MIX_ID_PREFIX) -> "pont ${item.mediaId.removePrefix(FostivaMediaService.MIX_ID_PREFIX)}"
    else -> "segment song=${item.mediaId} [${item.clippingConfiguration.startPositionMs}→${item.clippingConfiguration.endPositionMs.takeIf { it != C.TIME_END_OF_SOURCE } ?: "fin"}]"
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.seamPlayingChanged(isPlaying: Boolean) {
    val now = android.os.SystemClock.elapsedRealtime()
    if (isPlaying) { if (seamSince == null) seamSince = now }
    else seamSince?.let { seamAccumMs += (now - it).coerceAtLeast(0L); seamSince = null }
}

/** À appeler à CHAQUE changement d'élément : rapporte l'élément terminé, puis démarre l'horloge du nouveau. */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.seamTransition(newItem: MediaItem?) {
    val now = android.os.SystemClock.elapsedRealtime()
    seamSince?.let { seamAccumMs += (now - it).coerceAtLeast(0L) }
    val label = seamLabel
    if (label != null && seamExpectedMs > 0L) {
        val delta = seamAccumMs - seamExpectedMs
        val msg = "RACCORD mesuré : $label a joué ${seamAccumMs}ms pour ${seamExpectedMs}ms attendus → écart ${if (delta >= 0) "+" else ""}${delta}ms" +
                (if (seamTainted) " (mesure invalidée : seek ou rechargement)" else if (kotlin.math.abs(delta) > 60) " ⚠ SUSPECT (> 60 ms)" else " ✓")
        if (!seamTainted && kotlin.math.abs(delta) > 60) mixWarn(msg) else mixLog(msg)
    }
    seamLabel = seamDescribe(newItem)
    seamExpectedMs = expectedLengthMs(newItem)
    seamAccumMs = 0L
    seamTainted = false
    seamSince = if (player.isPlaying) now else null
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.seamTaint() { seamTainted = true }

/** Nouveau chargement : on oublie l'élément précédent (aucun rapport trompeur sur un morceau interrompu). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.seamReset() { seamLabel = null; seamExpectedMs = -1L; seamAccumMs = 0L; seamSince = null; seamTainted = true }

/** Seek hors de l'extrait en cours : on repasse en lecture simple du morceau courant à la position demandée. */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.seekInMixContext(target: Long) {
    val song = queueManager.currentSong
    val item = player.currentMediaItem
    if (song == null || item == null) { player.seekTo(target); return }
    if (!item.mediaId.startsWith(FostivaMediaService.MIX_ID_PREFIX)) {
        val start = item.clippingConfiguration.startPositionMs
        val end = item.clippingConfiguration.endPositionMs
        if (target >= start && (end == C.TIME_END_OF_SOURCE || target < end - 300L)) { seamTaint(); player.seekTo(target - start); return }
    }
    mixLog("seek à ${target}ms hors de l'extrait en cours — conversion en lecture simple de '${song.title}'")
    seamTaint()
    resetMixState()
    player.setMediaItem(segmentItem(song, 0L, null), target.coerceAtLeast(0L))
    player.prepare()
}