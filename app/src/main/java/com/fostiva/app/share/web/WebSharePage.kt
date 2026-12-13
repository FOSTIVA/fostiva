package com.fostiva.app.share.web

import android.content.Context
import com.fostiva.app.R
import com.fostiva.app.data.entity.SongEntity
import com.fostiva.app.i18n.AppLanguage
import com.fostiva.app.share.service.ShareTexts
import androidx.compose.ui.graphics.Color
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.ui.theme.BrandPrimaryDark
import com.fostiva.app.ui.theme.ColorMath
import com.fostiva.app.ui.theme.NeutralDark600
import com.fostiva.app.ui.theme.NeutralDark800
import com.fostiva.app.ui.theme.NeutralDark950
import com.fostiva.app.ui.theme.NeutralLight100
import com.fostiva.app.ui.theme.NeutralLight200
import com.fostiva.app.ui.theme.NeutralLight50
import com.fostiva.app.ui.theme.TextOnDark
import com.fostiva.app.ui.theme.TextOnDarkSecondary
import com.fostiva.app.ui.theme.TextOnLight
import com.fostiva.app.ui.theme.TextOnLightSecondary
import com.fostiva.app.ui.theme.White

/**
 * Fostiva — Page web servie à l'autre téléphone en mode « Sans Fostiva / sans Internet ».
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — page 100 % autonome : aucun script, aucune police, aucune image, aucune ressource externe
 * ════════════════════════════════════════════════════════════════════
 * Tous les textes viennent des ressources (traduites) dans la langue choisie dans Fostiva ; le sens d'écriture
 * (arabe) est appliqué. Les couleurs reprennent celles de l'application (thème clair / sombre du téléphone).
 * Chaque titre est un lien vers `/t/<numéro>` ; « tout télécharger » pointe vers `/all.zip`.
 */
object WebSharePage {

    /** Couleur Compose → #RRGGBB pour le CSS : la page web reprend EXACTEMENT les couleurs de l'app (ui/theme/Color.kt). */
    private fun hex(color: Color): String = ColorMath.toCssHex(color)

    fun build(context: Context, language: AppLanguage, songs: List<SongEntity>, names: List<String>): String {
        val count = context.resources.getQuantityString(R.plurals.share_count_tracks, songs.size, songs.size)
        val totalSize = ShareTexts.formatBytes(context, songs.sumOf { it.fileSizeBytes })
        val download = esc(context.getString(R.string.share_web_page_download))
        val rows = songs.indices.joinToString("\n") { i ->
            val song = songs[i]
            val title = song.title.ifBlank { names[i] }
            val details = listOf(song.artist, ShareTexts.formatBytes(context, song.fileSizeBytes))
                .filter { it.isNotBlank() && !it.equals("<unknown>", ignoreCase = true) }
                .joinToString(" · ")
            """<li><div class="t"><b>${esc(title)}</b><span>${esc(details)}</span></div><a class="b s" href="/t/$i" download>$download</a></li>"""
        }
        return """<!DOCTYPE html>
<html lang="${language.code}" dir="${if (language.isRtl) "rtl" else "ltr"}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light dark">
<title>${esc(context.getString(R.string.share_web_page_title))}</title>
<style>
:root{--bg:${hex(NeutralLight100)};--card:${hex(NeutralLight50)};--ink:${hex(TextOnLight)};--sub:${hex(TextOnLightSecondary)};--line:${hex(NeutralLight200)};--accent:${hex(BrandPrimaryDark)};--onaccent:${hex(White)}}
@media(prefers-color-scheme:dark){:root{--bg:${hex(NeutralDark950)};--card:${hex(NeutralDark800)};--ink:${hex(TextOnDark)};--sub:${hex(TextOnDarkSecondary)};--line:${hex(NeutralDark600)};--accent:${hex(BrandPrimary)};--onaccent:${hex(NeutralDark950)}}}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--ink);font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;line-height:1.45}
main{max-width:640px;margin:0 auto;padding:20px 16px 40px}
.brand{color:var(--accent);font-weight:800;letter-spacing:.14em;font-size:14px}
h1{font-size:24px;margin:6px 0 4px}
p{color:var(--sub);margin:0 0 16px}
.b{display:inline-block;background:var(--accent);color:var(--onaccent);text-decoration:none;font-weight:700;border-radius:999px;padding:12px 22px;text-align:center}
.b.all{display:block;font-size:17px;padding:15px 22px;margin-bottom:6px}
.b.s{padding:8px 16px;font-size:14px;white-space:nowrap}
.hint{font-size:13px;margin:6px 4px 18px}
ul{list-style:none;margin:0;padding:0}
li{display:flex;align-items:center;gap:12px;justify-content:space-between;background:var(--card);border:1px solid var(--line);border-radius:16px;padding:10px 12px 10px 14px;margin-bottom:8px}
.t{min-width:0}
.t b{display:block;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.t span{display:block;color:var(--sub);font-size:13px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
footer{color:var(--sub);font-size:12px;text-align:center;margin-top:22px}
</style>
</head>
<body>
<main>
<div class="brand">Fostiva</div>
<h1>${esc(context.getString(R.string.share_web_page_title))}</h1>
<p>${esc(context.getString(R.string.share_web_page_intro, count, totalSize))}</p>
<a class="b all" href="/all.zip" download>${esc(context.getString(R.string.share_web_page_download_all))}</a>
<p class="hint">${esc(context.getString(R.string.share_web_page_zip_hint))}</p>
<ul>
$rows
</ul>
<footer>${esc(context.getString(R.string.share_web_page_footer))}</footer>
</main>
</body>
</html>"""
    }

    /** Échappe le texte inséré dans la page (titres et artistes viennent des étiquettes des fichiers : jamais de confiance). */
    private fun esc(s: String): String = buildString(s.length + 16) {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
            '"' -> append("&quot;"); '\'' -> append("&#39;")
            else -> append(c)
        }
    }
}