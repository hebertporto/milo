package io.github.hebertporto.milo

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
class WakeUp : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val energy = c.getSystemService(PowerManager::class.java)
        if (!energy.isInteractive) {
            Device(c).log("screen lit by the wake-up")
            // It only turns it on: after that, the app's window keeps the screen lit.
            @Suppress("DEPRECATION")
            energy.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "milo:wake-up").acquire(LIT_MS)
        }
        mark(c, minutes(c))
    }

    companion object {
        private const val LIT_MS = 10_000L

        private fun minutes(c: Context) = c.getSharedPreferences("preferences", Context.MODE_PRIVATE).getInt("wakes_at", Caretaker().wakesAt)

        fun next(now: LocalDateTime, wakesAt: Int): LocalDateTime {
            val today = now.toLocalDate().atTime(LocalTime.of(wakesAt / 60, wakesAt % 60))
            return if (today > now) today else today.plusDays(1)
        }

        fun moment(now: LocalDateTime, wakesAt: Int, task: LocalDateTime?): LocalDateTime = next(now, wakesAt).let { if (task != null && task < it) task else it }

        /** Setting it again replaces the previous alarm. */
        fun mark(c: Context, wakesAt: Int, /** A task that calls before that. */ task: LocalDateTime? = null) {
            val moment = moment(LocalDateTime.now(), wakesAt, task).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val request = PendingIntent.getBroadcast(c, 0, Intent(c, WakeUp::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val alarms = c.getSystemService(AlarmManager::class.java)
            // From Android 12 on, the exact time needs a separate permission. The S9+ does not need it.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, moment, request)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, moment, request)
        }
    }
}
