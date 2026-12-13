package com.fostiva.app.viewmodel

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.lifecycle.ViewModel
import com.fostiva.app.R
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.util.AppVersion
import com.fostiva.app.util.DiagnosticReport
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/**
 * Fostiva — Préférences › Aide et diagnostic : état de la page et préparation de l'e-mail de support.
 *
 * NOUVEAU FICHIER. Toute la mécanique (archive, intent) est dans [DiagnosticReport] ; ici : résumé affiché, indicateur
 * « préparation en cours », texte du message (traduit dans la langue de l'application) et effacement des journaux.
 */
@HiltViewModel
class DiagnosticViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val report: DiagnosticReport,
    private val log: DjLogger,
) : ViewModel() {

    private val _stats = MutableStateFlow(report.recentStats())
    val stats: StateFlow<DiagnosticReport.Stats> = _stats.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    fun onPageOpened() {
        _stats.value = report.recentStats()
        log.log(DjLogger.Category.DIAGNOSTIC, "Page Aide et diagnostic ouverte : ${_stats.value.fileCount} fichier(s) de log dans les 3 derniers jours (${_stats.value.totalBytes} octets).")
    }

    /**
     * Prépare l'e-mail de support (archive des journaux + message prérempli). Retourne l'Intent à lancer, ou null en cas
     * d'échec. Le message contient une zone à compléter par l'utilisateur et, dessous, les informations techniques.
     */
    suspend fun prepareMail(): Intent? {
        if (_busy.value) return null
        _busy.value = true
        try {
            log.log(DjLogger.Category.DIAGNOSTIC, "« Écrire au support » touché : préparation de l'archive des journaux.")
            val archive = report.buildArchive() ?: return null
            val tech = context.getString(
                R.string.diag_mail_tech,
                AppVersion.NAME, Build.VERSION.RELEASE, Build.VERSION.SDK_INT,
                "${Build.MANUFACTURER} ${Build.MODEL}", LocaleManager.effectiveLanguage(context).code,
            )
            val body = context.getString(R.string.diag_mail_intro) + "\n\n\n\n" + "──────────" + "\n" + tech
            return report.buildMailIntent(
                archive = archive,
                subject = context.getString(R.string.diag_mail_subject, AppVersion.NAME),
                body = body,
                chooserTitle = context.getString(R.string.diag_mail_chooser),
            )
        } finally {
            _busy.value = false
        }
    }

    fun onMailLaunched(success: Boolean, error: Throwable?) {
        if (success) log.log(DjLogger.Category.DIAGNOSTIC, "Client e-mail ouvert avec l'archive jointe (rien n'est envoyé tant que l'utilisateur n'appuie pas sur Envoyer).")
        else log.logWarn(DjLogger.Category.DIAGNOSTIC, "Aucun client e-mail disponible : ${error?.javaClass?.simpleName}: ${error?.message}")
    }

    /** Efface les journaux des sessions précédentes (la session en cours est conservée) et rafraîchit le résumé. */
    fun clearLogs() {
        log.deleteOtherSessions()
        _stats.value = report.recentStats()
    }
}