package com.fostiva.app.share.token

import android.net.Uri
import android.util.Base64
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.model.ShareTransport

/**
 * Encode / décode le jeton en URL https :
 * `https://fostiva.com/r#v=1&s=<sid>&k=<secret>&t=<h|p>&n=<ssid>&p=<pass>&c=<2|3>&o=<port>&a=<ip>&g=<package>&l=<ip,ip>&h=1`
 *
 * Les données sont dans le FRAGMENT (après #) : il n'est jamais envoyé à un serveur, même si le lien
 * s'ouvre dans un navigateur (cas d'un téléphone sans Fostiva, redirigé vers la page de secours de fostiva.com).
 */
object ShareTokenCodec {

    private val B64 = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

    fun looksLikeToken(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
                uri.host.equals(ShareConfig.LINK_HOST, ignoreCase = true) &&
                uri.path?.trimEnd('/') == ShareConfig.LINK_PATH &&
                !uri.encodedFragment.isNullOrEmpty()
    }

    fun encode(token: ShareToken): String {
        val sb = StringBuilder(ShareConfig.LINK_BASE)
        sb.append("#v=").append(ShareConfig.PROTOCOL_VERSION)
        sb.append("&s=").append(Uri.encode(token.sessionId))
        sb.append("&k=").append(Base64.encodeToString(token.secret, B64))
        sb.append("&t=").append(token.transport.code)
        if (token.ssid.isNotBlank()) sb.append("&n=").append(Uri.encode(token.ssid))
        if (token.passphrase.isNotBlank()) sb.append("&p=").append(Uri.encode(token.passphrase))
        sb.append("&c=").append(token.security)
        sb.append("&o=").append(token.port)
        token.ipHint?.let { sb.append("&a=").append(Uri.encode(it)) }
        if (token.appPackage.isNotBlank()) sb.append("&g=").append(Uri.encode(token.appPackage))
        if (token.lanHosts.isNotEmpty()) sb.append("&l=").append(Uri.encode(token.lanHosts.joinToString(",")))
        if (token.hiddenSsid) sb.append("&h=1")
        return sb.toString()
    }

    fun decode(url: String): ShareToken {
        if (!looksLikeToken(url)) throw ShareException(UiText.res(R.string.share_error_not_a_token), "URL non reconnue: $url")
        val fragment = Uri.parse(url).encodedFragment.orEmpty()
        val map = HashMap<String, String>()
        fragment.split('&').forEach { part ->
            val i = part.indexOf('=')
            if (i > 0) map[part.substring(0, i)] = Uri.decode(part.substring(i + 1))
        }
        fun need(key: String): String =
            map[key]?.takeIf { it.isNotEmpty() } ?: throw ShareException(UiText.res(R.string.share_error_token_incomplete), "champ '$key' manquant")

        val version = need("v").toIntOrNull()
        if (version != ShareConfig.PROTOCOL_VERSION)
            throw ShareException(UiText.res(R.string.share_error_token_other_version), "protocole $version != ${ShareConfig.PROTOCOL_VERSION}")
        val secret = runCatching { Base64.decode(need("k"), B64) }.getOrNull()
        if (secret == null || secret.size != 16) throw ShareException(UiText.res(R.string.share_error_token_invalid), "secret illisible")
        val transport = ShareTransport.fromCode(need("t")) ?: throw ShareException(UiText.res(R.string.share_error_token_invalid), "transport inconnu")
        val port = need("o").toIntOrNull()?.takeIf { it in 1..65535 } ?: throw ShareException(UiText.res(R.string.share_error_token_invalid), "port invalide")
        return ShareToken(
            sessionId = need("s"),
            secret = secret,
            transport = transport,
            // Mode « même Wi-Fi » : aucun SSID / mot de passe (pas de lien à créer).
            ssid = if (transport == ShareTransport.LAN) map["n"].orEmpty() else need("n"),
            passphrase = if (transport == ShareTransport.LAN) map["p"].orEmpty() else need("p"),
            security = if (map["c"] == "3") 3 else 2,
            port = port,
            ipHint = map["a"]?.takeIf { it.isNotBlank() },
            appPackage = map["g"].orEmpty(),
            lanHosts = map["l"]?.split(',')?.filter { it.isNotBlank() }.orEmpty(),
            hiddenSsid = map["h"] == "1",
        )
    }
}