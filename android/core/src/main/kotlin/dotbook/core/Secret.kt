package dotbook.core

import java.security.SecureRandom
import java.text.Normalizer
import kotlinx.serialization.json.*
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

// Turns a password into the secret that signs in, and into the key that unlocks an encrypted journal. The server only
// ever sees the first. spec/secret.json has cases
// that the web app must get the same answers for.

/** How to do it, as the server keeps it for each account. */
data class Kdf(val alg: String, val m: Int, val t: Int, val p: Int, val salt: String) {
    fun toJson() = buildJsonObject {
        put("alg", alg)
        put("m", m)
        put("t", t)
        put("p", p)
        put("salt", salt)
    }

    /** A server that asks for less may want a secret that is easy to guess the password from. */
    val safe
        get() = alg == "argon2id" && m in 19456..262144 && t in 2..20 && p in 1..4 && SALT.matches(salt)

    private companion object {
        val SALT = Regex("([0-9a-f]{2}){16,64}")
    }
}

fun kdfFrom(o: JsonObject) =
    Kdf(
        o.text("alg"),
        o["m"]!!.jsonPrimitive.int,
        o["t"]!!.jsonPrimitive.int,
        o["p"]!!.jsonPrimitive.int,
        o.text("salt"),
    )

class UnsafeKdf : java.io.IOException("unsafe kdf")

/** For a new password. */
fun newKdf() = Kdf("argon2id", 65536, 3, 1, ByteArray(16).also(SecureRandom()::nextBytes).toHexString())

/**
 * [secret] shows the server that a password is right. [unlock] opens the locked copy of the journal's key. It stays
 * here, and can't be worked out from the secret.
 */
class Secrets(val secret: String, val unlock: ByteArray)

internal fun secretsFrom(master: ByteArray) =
    Secrets(hmac(master, "dotbook sign-in v1").toHexString(), hmac(master, "dotbook unlock v1"))

fun signInSecret(password: String, kdf: Kdf) = fromPassword(password, kdf).secret

/** Slow on purpose: up to a second or two on a phone. */
fun fromPassword(password: String, kdf: Kdf): Secrets {
    if (!kdf.safe) throw UnsafeKdf()
    val master = ByteArray(32)
    Argon2BytesGenerator().apply {
        init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(kdf.m)
                .withIterations(kdf.t)
                .withParallelism(kdf.p)
                .withSalt(kdf.salt.hexToByteArray())
                .build()
        )
        generateBytes(Normalizer.normalize(password, Normalizer.Form.NFKC).toByteArray(), master)
    }
    return secretsFrom(master)
}
