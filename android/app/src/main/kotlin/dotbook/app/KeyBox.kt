package dotbook.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Wraps the key of an encrypted journal, so that the app's files alone don't open it. */
interface KeyBox {
    fun close(key: ByteArray): String

    /** null when it can't be opened, for example after the app's files were moved to another phone. */
    fun open(box: String): ByteArray?
}

/** With a key that Android keeps, in hardware where the phone has it, and never gives out. */
object PhoneKeyBox : KeyBox {
    private const val STORE = "AndroidKeyStore"
    private const val NAME = "journal"
    private const val NONCE = 12

    private fun phoneKey(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let {
            return it
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            NAME,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
            }
            .generateKey()
    }

    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    override fun close(key: ByteArray): String {
        val c = cipher().apply { init(Cipher.ENCRYPT_MODE, phoneKey()) }
        return Base64.getEncoder().encodeToString(c.iv + c.doFinal(key))
    }

    override fun open(box: String): ByteArray? =
        try {
            val all = Base64.getDecoder().decode(box)
            val how = GCMParameterSpec(128, all, 0, NONCE)
            cipher().apply { init(Cipher.DECRYPT_MODE, phoneKey(), how) }.doFinal(all, NONCE, all.size - NONCE)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: java.security.ProviderException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
}
