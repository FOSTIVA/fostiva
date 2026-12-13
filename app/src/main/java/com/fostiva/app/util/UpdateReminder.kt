package com.fostiva.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Fostiva — Règles de la bannière de rappel de mise à jour (100 % hors ligne).
 *
 * NOUVEAU FICHIER. Aucun appel réseau : Fostiva ne SAIT PAS si une version plus récente existe. Il se contente de rappeler
 * à l'utilisateur, quand l'installation commence à dater, d'aller voir lui-même la page de téléchargement.
 *
 * RÈGLES (décidées avec l'éditeur) :
 *  - le rappel apparaît quand [REMIND_AFTER_DAYS] jours se sont écoulés depuis la date de référence = la plus récente entre
 *    la dernière installation/mise à jour de l'APK (`lastUpdateTime`) et le dernier « Je suis à jour » ;
 *  - « Plus tard » et « Voir la dernière version » reportent au lendemain ([SNOOZE_MS]) : la bannière revient donc
 *    chaque jour tant que l'utilisateur n'a pas touché « Je suis à jour » ;
 *  - « Je suis à jour » repart de zéro : prochain rappel dans 20 jours ;
 *  - aucune croix : l'utilisateur choisit l'un des trois boutons.
 */
object UpdateReminder {

    /** Nombre de jours après lesquels le rappel apparaît. */
    const val REMIND_AFTER_DAYS = 20

    private const val DAY_MS = 24L * 3600 * 1000

    /** Délai de report (« Plus tard » / « Voir la dernière version ») : le lendemain. */
    const val SNOOZE_MS = DAY_MS

    /** Date (ms) de la dernière installation ou mise à jour de l'APK ; 0 si elle est illisible (la bannière ne s'affiche alors pas). */
    @Suppress("DEPRECATION")
    fun installTimeMs(context: Context): Long =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)

    /** Date de référence du décompte : la plus récente entre l'installation et le dernier « Je suis à jour ». */
    fun referenceTimeMs(installedMs: Long, upToDateMs: Long): Long = maxOf(installedMs, upToDateMs)

    /** Faut-il afficher la bannière maintenant ? (Horloge incohérente ou date inconnue → non : on ne devine pas.) */
    fun shouldShow(nowMs: Long, installedMs: Long, upToDateMs: Long, snoozedUntilMs: Long): Boolean {
        val reference = referenceTimeMs(installedMs, upToDateMs)
        if (reference <= 0L || reference > nowMs) return false
        if (nowMs < snoozedUntilMs) return false
        return nowMs - reference >= REMIND_AFTER_DAYS * DAY_MS
    }

    /** Ouvre la page de téléchargement dans le navigateur (adresse sans paramètre de suivi). Retourne l'erreur, ou null si lancé. */
    fun openDownloadPage(context: Context): Throwable? = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(LegalIdentity.DOWNLOAD_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.exceptionOrNull()
}