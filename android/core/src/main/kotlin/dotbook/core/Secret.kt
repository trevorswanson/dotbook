package dotbook.core

import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.*
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

// Turns a password into the secret that signs in. The server only ever sees the secret. spec/secret.json has cases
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

/** Slow on purpose: up to a second or two on a phone. */
fun signInSecret(password: String, kdf: Kdf): String {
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
    // The master stays here. Encrypting the journal will take another secret from it, which can't be worked out from
    // this one.
    return Mac.getInstance("HmacSHA256")
        .apply { init(SecretKeySpec(master, "HmacSHA256")) }
        .doFinal("dotbook sign-in v1".toByteArray())
        .toHexString()
}
