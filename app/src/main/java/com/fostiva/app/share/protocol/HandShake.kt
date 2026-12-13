package com.fostiva.app.share.protocol

import android.util.Base64
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.crypto.FrameCipher
import com.fostiva.app.share.crypto.SessionKeys
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.token.ShareToken
import com.fostiva.app.share.token.ShareTokenFactory
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import javax.inject.Inject

/**
 * Poignée de main en 3 temps (le récepteur parle en premier) :
 *  1. HELLO (clair) récepteur → émetteur : version, identifiant de session, nonce récepteur, identité.
 *  2. HELLO_ACK (clair) émetteur → récepteur : nonce émetteur, identité.
 *     → les deux côtés dérivent la clé AES = HKDF(secret du jeton, nonces).
 *  3. PROOF chiffré dans les deux sens : prouve que le pair connaît le secret (sinon AES-GCM échoue).
 */
class Handshake @Inject constructor(private val log: ShareLog) {

    private val b64 = Base64.NO_WRAP

    fun asEmitter(
        input: DataInputStream,
        output: DataOutputStream,
        token: ShareToken,
        local: PeerInfo,
    ): SecureSession {
        val hello = PlainFrameIO.read(input)
        if (hello.type != FrameType.HELLO)
            throw ShareException(UiText.res(R.string.share_error_invalid_connection), "premier message ${FrameType.name(hello.type)} au lieu de HELLO")
        val json = JSONObject(hello.text())
        val sid = json.optString("sid")
        val version = json.optInt("v")
        log.i("HANDSHAKE", "[émetteur] HELLO reçu sid=$sid v=$version")
        if (sid != token.sessionId || version != ShareConfig.PROTOCOL_VERSION) {
            reject(output, if (sid != token.sessionId) "session" else "version")
            throw ShareException(UiText.res(R.string.share_error_connection_refused), "HELLO rejeté (sid=$sid attendu=${token.sessionId} v=$version)")
        }
        val receiverNonce = Base64.decode(json.getString("nr"), b64)
        val peer = PeerInfo.fromJson(json.getJSONObject("info"))
        val emitterNonce = ShareTokenFactory.newNonce()
        val ack = JSONObject().put("ok", true).put("ne", Base64.encodeToString(emitterNonce, b64)).put("info", local.toJson())
        PlainFrameIO.write(output, FrameType.HELLO_ACK, ack.toString().toByteArray())

        val cipher = FrameCipher(
            SessionKeys.derive(token.secret, emitterNonce, receiverNonce),
            FrameCipher.DIRECTION_EMITTER, FrameCipher.DIRECTION_RECEIVER,
        )
        val channel = SecureChannel(input, output, cipher)
        val proof = channel.expect(FrameType.PROOF).text()
        if (proof != "R:${token.sessionId}") throw ShareException(UiText.res(R.string.share_error_token_invalid), "PROOF récepteur incorrect")
        channel.sendText(FrameType.PROOF, "E:${token.sessionId}")
        log.i("HANDSHAKE", "[émetteur] canal chiffré OK avec ${peer.describe()}")
        return SecureSession(channel, peer)
    }

    fun asReceiver(
        input: DataInputStream,
        output: DataOutputStream,
        token: ShareToken,
        local: PeerInfo,
    ): SecureSession {
        val receiverNonce = ShareTokenFactory.newNonce()
        val hello = JSONObject()
            .put("v", ShareConfig.PROTOCOL_VERSION).put("sid", token.sessionId)
            .put("nr", Base64.encodeToString(receiverNonce, b64)).put("info", local.toJson())
        PlainFrameIO.write(output, FrameType.HELLO, hello.toString().toByteArray())
        log.i("HANDSHAKE", "[récepteur] HELLO envoyé")

        val ackFrame = PlainFrameIO.read(input)
        if (ackFrame.type != FrameType.HELLO_ACK)
            throw ShareException(UiText.res(R.string.share_error_invalid_connection), "réponse ${FrameType.name(ackFrame.type)} au lieu de HELLO_ACK")
        val ack = JSONObject(ackFrame.text())
        if (!ack.optBoolean("ok")) {
            val reason = ack.optString("reason")
            throw ShareException(
                if (reason == "version") UiText.res(R.string.share_error_incompatible_version)
                else UiText.res(R.string.share_error_token_expired),
                "HELLO_ACK refusé: $reason",
            )
        }
        val emitterNonce = Base64.decode(ack.getString("ne"), b64)
        val peer = PeerInfo.fromJson(ack.getJSONObject("info"))
        val cipher = FrameCipher(
            SessionKeys.derive(token.secret, emitterNonce, receiverNonce),
            FrameCipher.DIRECTION_RECEIVER, FrameCipher.DIRECTION_EMITTER,
        )
        val channel = SecureChannel(input, output, cipher)
        channel.sendText(FrameType.PROOF, "R:${token.sessionId}")
        val proof = channel.expect(FrameType.PROOF).text()
        if (proof != "E:${token.sessionId}") throw ShareException(UiText.res(R.string.share_error_token_invalid), "PROOF émetteur incorrect")
        log.i("HANDSHAKE", "[récepteur] canal chiffré OK avec ${peer.describe()}")
        return SecureSession(channel, peer)
    }

    private fun reject(output: DataOutputStream, reason: String) {
        runCatching {
            PlainFrameIO.write(output, FrameType.HELLO_ACK, JSONObject().put("ok", false).put("reason", reason).toString().toByteArray())
        }
    }
}