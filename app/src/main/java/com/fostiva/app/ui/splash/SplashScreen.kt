package com.fostiva.app.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fostiva.app.R
import com.fostiva.app.ui.theme.NeutralDark950
import com.fostiva.app.util.LegalIdentity
import kotlinx.coroutines.delay

/**
 * Fostiva — Splash Screen
 *
 * CORRECTIONS :
 *  1. Logo affiché sans rognage en cercle (Image raw, pas de clip(CircleShape)).
 *  2. Logo dimensionné DYNAMIQUEMENT et AU MAXIMUM : il occupe toute la largeur disponible (moins une marge
 *     réduite de 12 dp de chaque côté, au lieu de 32 dp) et sa hauteur est déduite de son ratio réel, lu dans
 *     le drawable lui-même. Sur un écran peu haut, sa largeur est limitée pour ne pas empiéter sur le badge
 *     du bas (hauteur réservée : [BOTTOM_RESERVED]). Aucune taille en dur pour le logo : pas de déformation,
 *     et l'affichage s'adapte à toutes les tailles d'écran (et à un éventuel futur changement de logo).
 *  3. Le mot "Fostiva" n'est plus affiché : seul le logo est montré.
 *  4. Slogan "Powerful. Trustworthy. Friendly."
 *     affiché sous le logo, en plus petit.
 *  5. Badge « Credits : Nicolas HOSTE » affiché en bas, ajusté à la largeur avec marge.
 *     AJOUT : une ligne discrète SOUS le badge indique la licence du code de l'application EN GÉNÉRAL
 *     (« Code source sous licence GPL v3 ») : les modèles d'IA (Essentia), le logo et les bibliothèques ont leur propre
 *     licence, détaillée dans Préférences › Crédits et licences. Le texte est une chaîne traduite ; le nom de la licence
 *     vient de [LegalIdentity.CODE_LICENSE].
 *  6. Durée minimum garantie à 1 500 ms (animation + délai si besoin).
 *     SplashActivity doit appeler [onSplashFinished] après la durée.
 *
 * Animation :
 *  - t=0ms   : Logo fade-in + scale 0.8→1.0 (350 ms)
 *  - t=400ms : Slogan fade-in (250 ms)
 *  - t=800ms : Badge fade-in (200 ms)
 *  - t=1500ms: [onSplashFinished] appelé (durée min garantie)
 */
@Composable
fun SplashScreen(
    onSplashFinished: () -> Unit = {},
) {
    val logoAlpha     = remember { Animatable(0f) }
    val logoScale     = remember { Animatable(0.85f) }
    val wordmarkAlpha = remember { Animatable(0f) }
    val badgeAlpha    = remember { Animatable(0f) }

    // Ratio largeur/hauteur du logo, lu directement dans le drawable : aucune dimension en dur.
    val logoPainter = painterResource(id = R.drawable.ic_fostiva_logo)
    val logoAspectRatio = logoPainter.intrinsicSize.let { size ->
        if (size.isSpecified && size.height > 0f) size.width / size.height else 1f
    }

    LaunchedEffect(Unit) {
        // 1. Logo entrance
        logoAlpha.animateTo(1f, tween(durationMillis = 350))
        logoScale.animateTo(1f, tween(durationMillis = 350))

        delay(50)

        // 2. Acronyme
        wordmarkAlpha.animateTo(1f, tween(durationMillis = 250))

        delay(200)

        // 3. Badge Fostiva
        badgeAlpha.animateTo(1f, tween(durationMillis = 200))

        // 4. Garantir 1 500 ms minimum depuis le début
        //    (350 + 50 + 250 + 200 + 200 = 1050 ms d'animation → attente supplémentaire)
        delay(450)

        onSplashFinished()
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(NeutralDark950),
    ) {
        // Largeur maximale du logo : toute la largeur moins les petites marges, mais sans manger la place du badge
        // (la colonne est centrée : on réserve [BOTTOM_RESERVED] en haut ET en bas, plus le slogan).
        val logoWidth: Dp = minOf(
            maxWidth - SIDE_MARGIN * 2,
            (maxHeight - BOTTOM_RESERVED * 2 - TAGLINE_BLOCK).coerceAtLeast(80.dp) * logoAspectRatio,
        )

        // ── Centre : Logo + Slogan ────────────────────────────────────────
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = SIDE_MARGIN),
        ) {
            // Logo Fostiva — le plus grand possible (voir [logoWidth]), hauteur déduite du ratio réel du
            // logo : jamais déformé, jamais rogné.
            Image(
                painter = logoPainter,
                contentDescription = stringResource(R.string.splash_logo_description),
                modifier = Modifier
                    .width(logoWidth)
                    .aspectRatio(logoAspectRatio)
                    .scale(logoScale.value)
                    .alpha(logoAlpha.value),
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Slogan
            Text(
                text = stringResource(R.string.splash_tagline),
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                color = Color.White.copy(alpha = 0.45f),
                letterSpacing = 0.5.sp,
                textAlign = TextAlign.Center,
                lineHeight = 16.sp,
                modifier = Modifier.alpha(wordmarkAlpha.value),
            )
        }

        // ── Bas de page : Badge crédits + licence du code ──────────────────
        Box(
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 40.dp)
                .alpha(badgeAlpha.value),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    painter = painterResource(id = R.drawable.ic_fostiva_badge),
                    contentDescription = stringResource(R.string.splash_badge_description, LegalIdentity.DEVELOPER_CREDIT),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.splash_license_line, LegalIdentity.CODE_LICENSE),
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.45f),
                    letterSpacing = 0.5.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp),
                )
            }
        }
    }
}

/** Marge latérale du logo (réduite pour qu'il prenne un maximum de place). */
private val SIDE_MARGIN = 12.dp

/** Hauteur réservée en bas (badge crédits + ligne de licence + marge) ; réservée aussi en haut pour garder le logo centré. */
private val BOTTOM_RESERVED = 160.dp

/** Hauteur du slogan + espace sous le logo. */
private val TAGLINE_BLOCK = 40.dp