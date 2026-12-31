package br.casa.robo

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
class Cofre(contexto: Context, private val agora: () -> Long = System::currentTimeMillis) {
    private val gaveta = contexto.getSharedPreferences("cofre", Context.MODE_PRIVATE)

    val temPin get() = gaveta.contains("pin")

    /** How long until it can be tried again, in ms. */
    val espera get() = (gaveta.getLong("espera_ate", 0) - agora()).coerceIn(0, ESPERA_MAX)

    fun criar(pin: String) {
        val sal = ByteArray(16).also { SecureRandom().nextBytes(it) }
        gaveta.edit().putString("sal", texto(sal)).putString("pin", texto(conta(pin, sal))).putInt("erros", 0).putLong("espera_ate", 0).apply()
    }

    fun abrir(pin: String): Boolean {
        if (!temPin || espera > 0) return false
        val certo = MessageDigest.isEqual(conta(pin, bytes("sal")), bytes("pin"))
        val erros = if (certo) 0 else gaveta.getInt("erros", 0) + 1
        // Every five errors, a wait that doubles: 30 s, 1 min, 2 min, up to 15 min.
        val castigo = if (erros > 0 && erros % 5 == 0) (30_000L shl (erros / 5 - 1).coerceAtMost(5)).coerceAtMost(ESPERA_MAX) else 0
        gaveta.edit().putInt("erros", erros).putLong("espera_ate", if (castigo > 0) agora() + castigo else 0).apply()
        return certo
    }

    private fun conta(pin: String, sal: ByteArray) =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), sal, 20_000, 256)).encoded

    private fun texto(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun bytes(chave: String) = Base64.decode(gaveta.getString(chave, ""), Base64.NO_WRAP)

    private companion object { const val ESPERA_MAX = 15 * 60_000L }
}
