package com.fostiva.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.fostiva.app.data.model.ThemeMode
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.ui.splash.SplashScreen
import com.fostiva.app.ui.theme.FostivaTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Fostiva — Activité Splash
 *
 * CORRECTIONS :
 *  1. On n'utilise plus l'API SplashScreen Android 12+ (installSplashScreen)
 *     qui affichait un fond blanc et ignorait notre logo custom.
 *  2. On affiche directement le Composable [SplashScreen] via setContent.
 *  3. La durée minimum de 1 500 ms est gérée dans [SplashScreen] via son
 *     callback [onSplashFinished] → on navigue vers MainActivity seulement
 *     quand le callback est invoqué.
 *  4. L'activity reste portrait uniquement (déclarée dans le Manifest).
 *  5. REFONTE PRÉFÉRENCES : le thème choisi (Système / Clair / Sombre) s'applique aussi ici.
 *  6. INTERNATIONALISATION : le contexte est enveloppé par [LocaleManager.wrap] pour que cet écran
 *     utilise la langue choisie (anglais tant que rien n'a été choisi).
 */
@SuppressLint("CustomSplashScreen")
@AndroidEntryPoint
class SplashActivity : ComponentActivity() {

    @Inject lateinit var userPreferences: UserPreferences

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            val themeMode by userPreferences.themeMode.collectAsState(initial = ThemeMode.SYSTEM)
            val useSystemColors by userPreferences.useSystemColors.collectAsState(initial = false)
            FostivaTheme(themeMode = themeMode, useSystemColors = useSystemColors) {
                SplashScreen(
                    onSplashFinished = {
                        startActivity(Intent(this, MainActivity::class.java))
                        finish()
                        // Pas d'animation de transition — effet fondu géré dans MainActivity
                        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                    }
                )
            }
        }
    }
}