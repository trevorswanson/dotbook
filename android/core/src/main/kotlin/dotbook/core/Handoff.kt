package dotbook.core

import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val POINT = 65
private const val HALF = 32
private const val NONCE = 12

private val encode = Base64.getUrlEncoder().withoutPadding()

private fun raw(key: ECPublicKey): ByteArray {
    fun half(n: BigInteger) = n.toByteArray().takeLast(HALF).toByteArray().let { ByteArray(HALF - it.size) + it }
    return byteArrayOf(4) + half(key.w.affineX) + half(key.w.affineY)
}

/**
 * Passkeys are used in the browser, which then has the key of an encrypted journal and gives it to the app in a link.
 * It closes the key in a box that only this can open. spec/handoff.json has a case.
 */
class Handoff private constructor(private val mine: PrivateKey, private val public: ByteArray) {
    /** For the browser. */
    val address: String = encode.encodeToString(public)

    /** Everything, to keep while the browser is open: Android may stop the app meanwhile. */
    fun toBytes(): ByteArray = public + mine.encoded

    /** Opens a box from the browser, or returns null. */
    fun open(box: String): ByteArray? =
        try {
            val all = Base64.getUrlDecoder().decode(box)
            require(all.size > POINT + NONCE && all[0].toInt() == 4)
            val page = all.copyOf(POINT)
            val spec = (KeyFactory.getInstance("EC").generatePublic(specOf(page)))
            val shared =
                KeyAgreement.getInstance("ECDH").run {
                    init(mine)
                    doPhase(spec, true)
                    generateSecret()
                }
            val key = hmac(shared, "dotbook handoff v1\n$address\n${encode.encodeToString(page)}")
            Cipher.getInstance("AES/GCM/NoPadding")
                .apply {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, all, POINT, NONCE))
                }
                .doFinal(all, POINT + NONCE, all.size - POINT - NONCE)
                .takeIf { it.size == HALF }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    companion object {
        private fun newPair() =
            KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

        /** The curve comes along with any key on it. */
        private val curve by lazy { (newPair().public as ECPublicKey).params }

        private fun specOf(point: ByteArray): ECPublicKeySpec {
            val x = BigInteger(1, point.copyOfRange(1, 1 + HALF))
            val y = BigInteger(1, point.copyOfRange(1 + HALF, POINT))
            return ECPublicKeySpec(ECPoint(x, y), curve)
        }

        fun start() = newPair().let { Handoff(it.private, raw(it.public as ECPublicKey)) }

        fun from(bytes: ByteArray) =
            Handoff(
                KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(bytes.copyOfRange(POINT, bytes.size))),
                bytes.copyOf(POINT),
            )
    }
}
