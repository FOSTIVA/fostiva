package com.fostiva.app.audio

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import com.fostiva.app.util.NotificationBranding
import androidx.core.app.ServiceCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.MainActivity
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.widget.FostivaWidgetContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Fostiva — Service de lecture : NOTIFICATION SYSTÈME DE LECTURE (titre, artiste, pochette) et notification de secours.
 *
 * ════════════════════════════════════════════════════════════════════════════════════════════════
 * CAUSE RACINE du « Fostiva est en cours d'exécution » une fois sur deux (voir discussion)
 * ════════════════════════════════════════════════════════════════════════════════════════════════
 *  La notification de lecture est fabriquée par Media3 (DefaultMediaNotificationProvider) à partir des
 *  MÉTADONNÉES du lecteur : `player.mediaMetadata`. Or TOUS les MediaItem du service étaient construits avec un
 *  simple `setUri()` + `setMediaId()` : AUCUN titre, AUCUN artiste, AUCUNE pochette n'était fourni.
 *  Media3 n'avait donc de quoi remplir la notification que si ExoPlayer, de lui-même, avait fini de relire les
 *  TAGS du fichier (ID3, Vorbis…) au moment où la notification était fabriquée — une course entre deux tâches
 *  asynchrones, d'où le « une fois sur deux » :
 *   - tags relus à temps            → titre et artiste affichés ;
 *   - tags relus trop tard / jamais → titre vide → le système n'affiche que « Fostiva est en cours d'exécution ».
 *  Pire : pendant un MIX F-Mix, le lecteur joue des WAV du cache (segments + pont) qui n'ont AUCUN tag → aucune
 *  métadonnée, jamais. Et quand les tags arrivent, ils ÉCRASENT le titre de la bibliothèque (qui peut avoir été
 *  corrigé dans l'éditeur de métadonnées) : le titre pouvait changer en cours de morceau.
 *
 * CORRECTIF (déterministe, plus aucune course) :
 *  1. [toNotificationMetadata] : chaque MediaItem porte les métadonnées de la BIBLIOTHÈQUE (titre, artiste, album,
 *     pochette en cache) — morceaux simples, segments d'origine, segments WAV et pont (qui porte le morceau B : le
 *     morceau « logique » bascule de A à B à l'entrée du pont).
 *  2. QueueAwarePlayer.getMediaMetadata() (voir FostivaServicePlayer.kt) renvoie ces métadonnées et ignore les tags
 *     relus par ExoPlayer : ce que voit le système = ce que voit l'utilisateur dans l'application.
 *  3. Même identifiant et même canal pour la notification de Media3 et pour celle du service (voir
 *     FostivaMediaService.installMediaNotificationProvider) : l'une REMPLACE l'autre sur place, sans doublon de
 *     canal dans les réglages Android.
 *  4. FILET DE SÉCURITÉ ([scheduleNotificationCheck]) : après chaque morceau chargé et chaque mise à jour Media3, on
 *     vérifie ~1,5 s plus tard que la notification affichée est bien celle du morceau en cours. Sinon : journal
 *     d'avertissement, relance de Media3, puis — en dernier recours — notification de SECOURS de Fostiva
 *     ([postFallbackNotification]) avec titre, artiste et boutons précédent / lecture-pause / suivant.
 *
 * Tout est tracé dans le fichier de logs commun (catégorie PLAYBACK, préfixe « [Notif] »).
 */

private const val NOTIF_TAG = "[Notif]"

/** Délai laissé à Media3 pour publier sa notification avant de la vérifier. */
private const val NOTIF_CHECK_DELAY_MS = 1_500L

/** Délai entre la relance de Media3 et la seconde vérification. */
private const val NOTIF_RETRY_DELAY_MS = 1_000L

/** Entrée de cache d'une pochette illisible (voir ArtworkExtractor) : à ne jamais donner au système. */
private const val BAD_ARTWORK_FILE = "0.jpg"

// ── Journal ────────────────────────────────────────────────────────

internal fun FostivaMediaService.notifLog(message: String) =
    djLogger.log(DjLogger.Category.PLAYBACK, "$NOTIF_TAG $message")

internal fun FostivaMediaService.notifWarn(message: String) =
    djLogger.logWarn(DjLogger.Category.PLAYBACK, "$NOTIF_TAG $message")

// ── Métadonnées du système (notification, écran verrouillé, Bluetooth, Android Auto) ────

/** Fichier de pochette utilisable (existant, non vide, pas l'entrée de cache corrompue), sinon null. */
internal fun Song.artworkFileOrNull(): File? =
    artworkPath
        ?.takeIf { it.isNotBlank() }
        ?.let(::File)
        ?.takeIf { it.isFile && it.length() > 0L && it.name != BAD_ARTWORK_FILE }

/** Artiste montré par le système : le même que dans l'application (champ artiste, sinon repli localisé). */
internal fun Song.notificationArtist(): String = artist.ifBlank { displayArtist }

/** Métadonnées de la bibliothèque pour un MediaItem : le système n'a plus à deviner depuis les tags du fichier. */
@OptIn(UnstableApi::class)
internal fun Song.toNotificationMetadata(): MediaMetadata {
    val builder = MediaMetadata.Builder()
        .setTitle(displayTitle)
        .setArtist(notificationArtist())
        .setIsPlayable(true)
        .setIsBrowsable(false)
    if (album.isNotBlank()) builder.setAlbumTitle(album)
    artworkFileOrNull()?.let { builder.setArtworkUri(Uri.fromFile(it)) }
    return builder.build()
}

/** Résumé lisible des métadonnées fournies au système (pour les logs). */
internal fun Song.describeNotificationMetadata(): String =
    "titre='$displayTitle', artiste='${notificationArtist()}', album='$album', pochette=${if (artworkFileOrNull() != null) "oui" else "non"}"

// ── Notification de secours de Fostiva ──────────────────────────────

/**
 * Notification propre à Fostiva : utilisée au démarrage du service (avant que Media3 n'ait publié la sienne) et en
 * dernier recours si la notification système n'affiche pas le bon morceau.
 *  - [song] null → « Prêt à jouer » ; sinon titre + artiste + boutons précédent / lecture-pause / suivant ;
 *  - un appui sur la notification ouvre l'application ;
 *  - même canal et même identifiant que celle de Media3 : elles se remplacent mutuellement.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.buildFallbackNotification(song: Song?, playing: Boolean): Notification {
    val openApp = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val builder = NotificationCompat.Builder(this, FostivaMediaService.CHANNEL_ID)
        .setContentTitle(song?.displayTitle ?: getString(R.string.notification_playback_idle_title))
        .setContentText(song?.notificationArtist() ?: getString(R.string.notification_playback_idle_text))
        .setContentIntent(openApp)
        .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
    // Habillage commun : icône « Fo » + couleur de marque (sans grande icône : la lecture montre la pochette).
    NotificationBranding.apply(builder, this, withLargeIcon = false)

    if (song != null) {
        // Les commandes passent par le MÊME chemin que celles du widget (voir FostivaMediaService.onStartCommand).
        builder.addAction(0, getString(R.string.cd_skip_previous), commandIntent(FostivaWidgetContent.ACTION_SKIP_PREV, 1))
        builder.addAction(0, getString(if (playing) R.string.cd_pause else R.string.cd_play), commandIntent(FostivaWidgetContent.ACTION_PLAY_PAUSE, 2))
        builder.addAction(0, getString(R.string.cd_skip_next), commandIntent(FostivaWidgetContent.ACTION_SKIP_NEXT, 3))
    }
    return builder.build()
}

@OptIn(UnstableApi::class)
private fun FostivaMediaService.commandIntent(action: String, requestCode: Int): PendingIntent =
    PendingIntent.getService(
        this, requestCode, FostivaWidgetContent.buildCommandIntent(this, action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

/** Passage au premier plan avec la notification « Prêt à jouer » (création du service). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.startFallbackForeground(reason: String) {
    ServiceCompat.startForeground(
        this, FostivaMediaService.NOTIFICATION_ID, buildInitialNotification(),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
    )
    notifLog("Service au premier plan avec la notification « Prêt à jouer » ($reason) — id=${FostivaMediaService.NOTIFICATION_ID}, canal='${FostivaMediaService.CHANNEL_ID}'")
}

/** DERNIER RECOURS : publie la notification Fostiva (titre + artiste du morceau en cours) à la place de celle de Media3. */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.postFallbackNotification(reason: String) {
    val song = queueManager.currentSong
    val playing = runCatching { player.isPlaying }.getOrDefault(false)
    runCatching {
        ServiceCompat.startForeground(
            this, FostivaMediaService.NOTIFICATION_ID, buildFallbackNotification(song, playing),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }.onSuccess {
        notifWarn("Notification de SECOURS Fostiva publiée ($reason) — ${song?.describeNotificationMetadata() ?: "aucun morceau"}, lecture=$playing")
    }.onFailure {
        notifWarn("ÉCHEC de la notification de secours ($reason) : ${it.javaClass.simpleName} — ${it.message}")
    }
}

// ── Surveillance : la notification affichée est-elle bien celle du morceau en cours ? ──

/** Photographie de la notification de lecture actuellement affichée par le système. */
private data class NotificationSnapshot(val present: Boolean, val title: String?, val text: String?, val channelId: String?)

private fun FostivaMediaService.readPlaybackNotification(): NotificationSnapshot {
    val manager = getSystemService(NotificationManager::class.java)
    val shown = manager.activeNotifications.firstOrNull { it.id == FostivaMediaService.NOTIFICATION_ID }
    val extras = shown?.notification?.extras
    return NotificationSnapshot(
        present = shown != null,
        title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        channelId = shown?.notification?.channelId,
    )
}

/** Une notification n'est attendue que si un morceau de la bibliothèque joue réellement sur ce téléphone. */
@OptIn(UnstableApi::class)
private fun FostivaMediaService.wantsPlaybackNotification(): Boolean = runCatching {
    !isLineInMode() && player.playWhenReady && queueManager.currentSong != null &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
}.getOrDefault(false)

/** Vrai si tout est en ordre (ou rien à vérifier) ; faux si la notification manque ou montre un autre titre. */
@OptIn(UnstableApi::class)
private fun FostivaMediaService.verifyPlaybackNotification(reason: String, attempt: Int): Boolean {
    if (!wantsPlaybackNotification()) return true
    val expectedTitle = player.currentMediaItem?.mediaMetadata?.title?.toString()
    val snapshot = runCatching { readPlaybackNotification() }.getOrElse {
        notifWarn("Vérification impossible (${it.javaClass.simpleName} : ${it.message}) — on suppose la notification correcte")
        return true
    }
    val ok = snapshot.present && (expectedTitle.isNullOrBlank() || snapshot.title == expectedTitle)
    if (ok) {
        if (attempt > 1) notifLog("Notification correcte après relance — titre='${snapshot.title}'")
        return true
    }
    notifWarn(
        "Notification INCORRECTE (vérif. n°$attempt, déclencheur : $reason) — présente=${snapshot.present}, titre affiché='${snapshot.title}', " +
                "texte='${snapshot.text}', canal='${snapshot.channelId}' ; attendu : titre='$expectedTitle'",
    )
    return false
}

/**
 * Programme (en annulant la précédente) la vérification de la notification. Filet de sécurité : le chemin normal est
 * désormais déterministe (métadonnées dans les MediaItem) ; ceci ne sert que si Media3 ou le système perdait une mise à jour.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.scheduleNotificationCheck(reason: String) {
    notifCheckJob?.cancel()
    notifCheckJob = mainScope.launch {
        delay(NOTIF_CHECK_DELAY_MS)
        if (verifyPlaybackNotification(reason, attempt = 1)) return@launch
        // 1) on demande à Media3 de refabriquer sa notification.
        notifRelaunching = true
        try {
            onUpdateNotification(mediaSession, true)
            notifLog("Relance de la notification demandée à Media3")
        } catch (e: Exception) {
            notifWarn("Relance de Media3 impossible : ${e.javaClass.simpleName} — ${e.message}")
        } finally {
            notifRelaunching = false
        }
        delay(NOTIF_RETRY_DELAY_MS)
        if (verifyPlaybackNotification(reason, attempt = 2)) return@launch
        // 2) toujours rien de correct : notification Fostiva.
        postFallbackNotification(reason)
    }
}