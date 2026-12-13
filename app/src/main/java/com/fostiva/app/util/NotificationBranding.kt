package com.fostiva.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.fostiva.app.R

/**
 * Fostiva — Habillage COMMUN de toutes les notifications (source unique).
 *
 * NOUVEAU FICHIER. Règle : toute notification de l'application (analyse DJ, « DJ prêt », partage, garde F-Mix,
 * lecture de secours…) passe par [apply], pour que l'utilisateur ne voie jamais autre chose que l'identité de l'app :
 *  - PETITE icône : `ic_stat_fostiva` (les lettres « Fo » de l'icône de l'application, tracés identiques). Android impose
 *    une silhouette monochrome : seule sa transparence compte, le système la dessine en blanc ;
 *  - COULEUR d'accent : `brand_primary` (le rouge de la marque, même ressource que le fond de l'icône adaptative) —
 *    c'est elle qui colore la petite icône dans le volet de notifications ;
 *  - GRANDE icône (facultative) : l'icône réelle du lanceur (`ic_launcher` : fond rouge + logo blanc), dessinée telle que
 *    l'utilisateur la voit sur son écran d'accueil. Absente de la notification de lecture, qui montre la pochette.
 */
object NotificationBranding {

    /** Taille de la grande icône, en dp (recommandation Android pour les notifications). */
    private const val LARGE_ICON_DP = 64

    @Volatile private var cachedLargeIcon: Bitmap? = null

    /** Applique petite icône + couleur (+ grande icône si [withLargeIcon]) et renvoie le même [builder] (chaînage). */
    fun apply(
        builder: NotificationCompat.Builder,
        context: Context,
        withLargeIcon: Boolean = true,
    ): NotificationCompat.Builder {
        builder
            .setSmallIcon(R.drawable.ic_stat_fostiva)
            .setColor(ContextCompat.getColor(context, R.color.brand_primary))
        if (withLargeIcon) largeIcon(context)?.let { builder.setLargeIcon(it) }
        return builder
    }

    /** Icône du lanceur rendue en bitmap (mise en cache : elle ne change pas pendant la vie du processus). */
    fun largeIcon(context: Context): Bitmap? {
        cachedLargeIcon?.let { return it }
        return try {
            val drawable = ContextCompat.getDrawable(context, R.mipmap.ic_launcher) ?: return null
            val sizePx = (LARGE_ICON_DP * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(Canvas(bitmap))
            cachedLargeIcon = bitmap
            bitmap
        } catch (e: Exception) {
            // Sans conséquence : la notification s'affiche simplement sans grande icône.
            android.util.Log.w("NotificationBranding", "grande icône indisponible : ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }
}