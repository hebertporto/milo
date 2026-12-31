package io.github.hebertporto.milo

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The settings PIN. It keeps curious people at home away; it does not resist someone who has the phone open on a computer.
 * Stores only the result of a one-way calculation, never the PIN.
 */
class Vault(context: Context, private val now: () -> Long = System::currentTimeMillis) {
    private val drawer = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    val hasPin get() = drawer.contains("pin")

    /** How long until it can be tried again, in ms. */
    val waiting get() = (drawer.getLong("wait_until", 0) - now()).coerceIn(0, WAIT_MAX)

    fun create(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        drawer.edit().putString("salt", text(salt)).putString("pin", text(hash(pin, salt))).putInt("errors", 0).putLong("wait_until", 0).apply()
    }

    fun open(pin: String): Boolean {
        if (!hasPin || waiting > 0) return false
        val right = MessageDigest.isEqual(hash(pin, bytes("salt")), bytes("pin"))
        val errorList = if (right) 0 else drawer.getInt("errors", 0) + 1
        // Every five errors, a wait that doubles: 30 s, 1 min, 2 min, up to 15 min.
        val penalty = if (errorList > 0 && errorList % 5 == 0) (30_000L shl (errorList / 5 - 1).coerceAtMost(5)).coerceAtMost(WAIT_MAX) else 0
        drawer.edit().putInt("errors", errorList).putLong("wait_until", if (penalty > 0) now() + penalty else 0).apply()
        return right
    }

    private fun hash(pin: String, salt: ByteArray) =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, 20_000, 256)).encoded

    private fun text(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun bytes(key: String) = Base64.decode(drawer.getString(key, ""), Base64.NO_WRAP)

    private companion object { const val WAIT_MAX = 15 * 60_000L }
}
