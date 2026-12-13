package com.fostiva.app.share.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.fostiva.app.R
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareUiState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Service au premier plan (type dataSync) : maintient le processus en vie pendant un partage, même si
 * l'utilisateur quitte l'app sans le vouloir. La session elle-même tourne dans [ShareSessionManager] ;
 * ce service ne fait que suivre son état pour la notification et s'arrêter à la fin.
 */
@AndroidEntryPoint
class ShareForegroundService : Service() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleManager.wrap(base))
    }

    @Inject lateinit var manager: ShareSessionManager
    @Inject lateinit var notifications: ShareNotificationFactory
    @Inject lateinit var log: ShareLog

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) manager.cancel(UiText.res(R.string.share_error_cancelled_from_notification), "Partage annulé depuis la notification.")
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        runCatching {
            ServiceCompat.startForeground(this, ShareConfig.NOTIFICATION_ID, notifications.build(manager.state.value), type)
        }.onFailure { log.e("SERVICE", "startForeground refusé", it) }
        log.i("SERVICE", "service au premier plan démarré")
        if (watcher == null) watcher = scope.launch { manager.state.collect { onState(it) } }
        return START_NOT_STICKY
    }

    private fun onState(state: ShareUiState) {
        val nm = getSystemService(NotificationManager::class.java)
        when {
            state.stage == ShareStage.IDLE -> stopSelfCleanly(remove = true)
            state.stage.isTerminal || (state.stage == ShareStage.TOKEN_RECEIVED && !manager.isBusy) -> {
                stopForeground(STOP_FOREGROUND_DETACH)
                nm.notify(ShareConfig.NOTIFICATION_ID, notifications.build(state, final = true))
                log.i("SERVICE", "fin de session (${state.stage}) : service arrêté")
                stopSelf()
            }
            else -> nm.notify(ShareConfig.NOTIFICATION_ID, notifications.build(state))
        }
    }

    private fun stopSelfCleanly(remove: Boolean) {
        stopForeground(if (remove) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    /** Android 15 : plafond de durée des services dataSync atteint → on arrête proprement. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        log.w("SERVICE", "délai maximal du service au premier plan atteint (type $fgsType)")
        manager.cancel(UiText.res(R.string.share_error_max_service_time), "Durée maximale du service atteinte.")
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CANCEL = "com.fostiva.app.share.ACTION_CANCEL"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ShareForegroundService::class.java))
        }
    }
}