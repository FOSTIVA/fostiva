package com.fostiva.app.share.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.fostiva.app.util.NotificationBranding
import com.fostiva.app.MainActivity
import com.fostiva.app.R
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareUiState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Notification du partage (obligatoire pour le service au premier plan) : étape, progression et bouton Annuler. */
@Singleton
class ShareNotificationFactory @Inject constructor(@ApplicationContext private val context: Context) {

    fun ensureChannel() {
        val nm = context.getSystemService(NotificationManager::class.java)
        // Contexte relu : celui de l'application reste figé dans la langue du démarrage du processus.
        val localized = LocaleManager.wrap(context)
        // createNotificationChannel met aussi à jour le nom si le canal existe déjà (changement de langue).
        nm.createNotificationChannel(
            NotificationChannel(
                ShareConfig.NOTIFICATION_CHANNEL_ID,
                localized.getString(R.string.share_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = localized.getString(R.string.share_notification_channel_desc) },
        )
    }

    fun build(state: ShareUiState, final: Boolean = false): Notification {
        ensureChannel()
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val localized = LocaleManager.wrap(context)
        val label = ShareTexts.stageLabel(state)?.asString(localized).orEmpty()
        val message = state.message?.asString(localized).orEmpty()
        val detail = when {
            final -> message.ifBlank { state.resultSummary?.asString(localized).orEmpty() }
            state.stage == ShareStage.TRANSFERRING -> localized.getString(
                R.string.share_notification_progress,
                (state.progressFraction * 100).toInt(),
                ShareTexts.formatSpeed(localized, state.speedBytesPerSec),
            )
            else -> message.ifBlank { localized.getString(R.string.share_notification_keep_foreground) }
        }
        val builder = NotificationCompat.Builder(context, ShareConfig.NOTIFICATION_CHANNEL_ID)
            .setContentTitle(label.ifBlank { localized.getString(R.string.share_notification_title_default) })
            .setContentText(detail)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(!final)
            .setAutoCancel(final)
        // Habillage commun : icône « Fo », couleur de marque et icône de l'application en grande icône.
        NotificationBranding.apply(builder, context)
        if (!final) {
            if (state.stage == ShareStage.TRANSFERRING) builder.setProgress(100, (state.progressFraction * 100).toInt(), false)
            else builder.setProgress(0, 0, true)
            val cancel = PendingIntent.getService(
                context, 1,
                Intent(context, ShareForegroundService::class.java).setAction(ShareForegroundService.ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, localized.getString(R.string.action_cancel), cancel)
        }
        return builder.build()
    }
}