package br.casa.robo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Turns the screen on at wake-up time. Turning the screen off with the side button stops the whole app:
 * without this, the morning routine would wait for someone to turn the phone on.
 */
class Despertar : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val energia = c.getSystemService(PowerManager::class.java)
        if (!energia.isInteractive) {
            Aparelho(c).registrar("tela acesa pelo despertar")
            // It only turns it on: after that, the app's window keeps the screen lit.
            @Suppress("DEPRECATION")
            energia.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "robo:despertar").acquire(ACESA_MS)
        }
        marcar(c, minutos(c))
    }

    companion object {
        private const val ACESA_MS = 10_000L

        private fun minutos(c: Context) = c.getSharedPreferences("gosto", Context.MODE_PRIVATE).getInt("acorda", Cuidador().acordaAs)

        fun proximo(agora: LocalDateTime, acordaAs: Int): LocalDateTime {
            val hoje = agora.toLocalDate().atTime(LocalTime.of(acordaAs / 60, acordaAs % 60))
            return if (hoje > agora) hoje else hoje.plusDays(1)
        }

        fun quando(agora: LocalDateTime, acordaAs: Int, tarefa: LocalDateTime?): LocalDateTime = proximo(agora, acordaAs).let { if (tarefa != null && tarefa < it) tarefa else it }

        /** Setting it again replaces the previous alarm. */
        fun marcar(c: Context, acordaAs: Int, /** A task that calls before that. */ tarefa: LocalDateTime? = null) {
            val quando = quando(LocalDateTime.now(), acordaAs, tarefa).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val pedido = PendingIntent.getBroadcast(c, 0, Intent(c, Despertar::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val alarmes = c.getSystemService(AlarmManager::class.java)
            // From Android 12 on, the exact time needs a separate permission. The S9+ does not need it.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmes.canScheduleExactAlarms()) alarmes.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, pedido)
            else alarmes.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, pedido)
        }
    }
}
