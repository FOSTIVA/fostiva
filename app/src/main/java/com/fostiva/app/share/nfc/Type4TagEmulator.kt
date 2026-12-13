package com.fostiva.app.share.nfc

/**
 * Logique pure (sans Android) d'un tag NFC Forum Type 4 en lecture seule, pilotée par des commandes APDU :
 * SELECT application (AID D2760000850101) → SELECT fichier CC (E103) → READ BINARY → SELECT fichier NDEF
 * (E104) → READ BINARY (2 octets de longueur NLEN puis le message). Séparée du service pour rester lisible.
 */
class Type4TagEmulator(
    private val ndefMessage: () -> ByteArray?,
    private val trace: (String) -> Unit = {},
) {
    private enum class Selected { NONE, APP, CC, NDEF }

    private var selected = Selected.NONE

    fun reset() { selected = Selected.NONE }

    fun process(apdu: ByteArray): ByteArray {
        if (apdu.size < 4) return SW_UNKNOWN
        val ins = apdu[1].toInt() and 0xFF
        val p1 = apdu[2].toInt() and 0xFF
        val p2 = apdu[3].toInt() and 0xFF
        return when (ins) {
            0xA4 -> select(apdu, p1, p2)
            0xB0 -> readBinary(apdu, p1, p2)
            else -> SW_INS_NOT_SUPPORTED
        }
    }

    private fun select(apdu: ByteArray, p1: Int, p2: Int): ByteArray {
        val lc = if (apdu.size > 4) apdu[4].toInt() and 0xFF else 0
        if (apdu.size < 5 + lc) return SW_WRONG_LENGTH
        val data = apdu.copyOfRange(5, 5 + lc)
        if (p1 == 0x04) {
            return if (data.contentEquals(AID) || data.contentEquals(AID_V1)) {
                selected = Selected.APP; trace("SELECT application OK (${if (data.contentEquals(AID)) "v2.0" else "v1.0"})"); SW_OK
            } else {
                trace("SELECT AID inconnu ${data.joinToString("") { "%02X".format(it) }} (autre lecteur/application NFC) → refusé")
                selected = Selected.NONE; SW_NOT_FOUND
            }
        }
        if (p1 == 0x00 && lc == 2 && selected != Selected.NONE) {
            return when {
                data.contentEquals(CC_ID) -> { selected = Selected.CC; trace("SELECT fichier CC"); SW_OK }
                data.contentEquals(NDEF_ID) ->
                    if (ndefMessage() != null) { selected = Selected.NDEF; trace("SELECT fichier NDEF"); SW_OK }
                    else { trace("SELECT NDEF refusé : aucune session de partage active"); SW_NOT_FOUND }
                else -> SW_NOT_FOUND
            }
        }
        return SW_NOT_FOUND
    }

    private fun readBinary(apdu: ByteArray, p1: Int, p2: Int): ByteArray {
        val offset = ((p1 and 0x7F) shl 8) or p2
        val le = if (apdu.size > 4) (apdu[4].toInt() and 0xFF).let { if (it == 0) 256 else it } else 256
        val file = when (selected) {
            Selected.CC -> CC_FILE
            Selected.NDEF -> ndefFile() ?: return SW_NOT_FOUND
            else -> return SW_CONDITIONS
        }
        if (offset > file.size) return SW_WRONG_PARAMS
        val end = minOf(file.size, offset + le)
        if (selected == Selected.NDEF && offset == 0) trace("READ NDEF (${file.size - 2} octets)")
        return file.copyOfRange(offset, end) + SW_OK
    }

    private fun ndefFile(): ByteArray? {
        val message = ndefMessage() ?: return null
        return byteArrayOf((message.size shr 8).toByte(), message.size.toByte()) + message
    }

    companion object {
        private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

        /** Application NDEF NFC Forum Type 4 : v2.0 puis v1.0 (les deux sont déclarées dans share_apdu_service.xml). */
        val AID = hex("D2760000850101")
        val AID_V1 = hex("D2760000850100")
        private val CC_ID = hex("E103")
        private val NDEF_ID = hex("E104")

        /** Capability Container : 15 octets, NDEF max 1024 octets, lecture seule. */
        private val CC_FILE = hex("000F20" + "00FF" + "00FF" + "0406" + "E104" + "0400" + "00" + "FF")

        val SW_OK = hex("9000")
        val SW_NOT_FOUND = hex("6A82")
        val SW_WRONG_PARAMS = hex("6B00")
        val SW_INS_NOT_SUPPORTED = hex("6D00")
        val SW_CONDITIONS = hex("6985")
        val SW_WRONG_LENGTH = hex("6700")
        val SW_UNKNOWN = hex("6F00")
    }
}