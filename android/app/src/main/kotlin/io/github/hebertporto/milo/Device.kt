package io.github.hebertporto.milo

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import io.github.hebertporto.milo.conversation.Network
import io.github.hebertporto.milo.conversation.SystemState
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Reads the phone's state and keeps the history. Changes no setting. */
class Device(private val context: Context) {
    data class Battery(val temperature: Float, val charge: Int, /** wall, usb, wireless or none. */ val source: String) { val pluggedIn get() = source != "none" }

    // Android's toString omits the seconds when they are zero.
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    private val energy = context.getSystemService(PowerManager::class.java)

    fun battery(): Battery {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        return Battery(
            // Zero is the answer of a sensor that does not know: indoors it is never zero degrees.
            temperature = if (tenths == 0) Float.NaN else tenths / 10f,
            charge = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1,
            source = when (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) {
                0 -> "none"
                BatteryManager.BATTERY_PLUGGED_AC -> "wall"
                BatteryManager.BATTERY_PLUGGED_USB -> "usb"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                else -> "other"
            },
        )
    }

    /** What Milo tells about himself. The network name is left out: Android 10 only shows it to apps that can see location. */
    fun system(losingCharge: Boolean): SystemState {
        val b = battery()
        val networks = context.getSystemService(ConnectivityManager::class.java)
        val r = networks?.getNetworkCapabilities(networks.activeNetwork)
        val sound = context.getSystemService(AudioManager::class.java)
        val disk = StatFs(context.filesDir.path)
        return SystemState(
            charge = b.charge.takeIf { it in 0..100 }, on = b.pluggedIn, losingCharge = losingCharge && b.pluggedIn, temperature = b.temperature.takeUnless { it.isNaN() },
            network = when {
                networks == null -> null
                r == null -> Network.NONE
                r.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Network.WIFI
                r.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Network.PHONE
                else -> Network.OTHER
            },
            // VALIDATED: Android checked that the internet answers, not just that there is Wi-Fi.
            internet = r?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            signal = r?.signalStrength?.takeIf { it in -120..-1 },
            freeGb = (disk.availableBytes / 1_000_000_000).toInt(), totalGb = (disk.totalBytes / 1_000_000_000).toInt(),
            volume = sound?.run { getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) },
            version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
            phone = if (Build.MODEL.startsWith("SM-G965")) "Samsung Galaxy S9 Plus" else "${Build.MANUFACTURER} ${Build.MODEL}",
            android = Build.VERSION.RELEASE,
        )
    }

    fun reading(b: Battery) = Reading(
        temperature = b.temperature,
        statusThermal = energy.currentThermalStatus,
        minuteOfDay = LocalTime.now().let { it.hour * 60 + it.minute },
        nowMs = SystemClock.elapsedRealtime(),
    )

    /**
     * One line per minute, to review a whole day later:
     * adb shell cat /sdcard/Android/data/io.github.hebertporto.milo/files/history.csv
     */
    fun record(l: Reading, b: Battery, c: Care, frames: FrameMeter.Summary?) {
        val line = "%s;%.1f;%d;%d;%s;%s;%s;%.2f;%s;%s".format(
            java.util.Locale.ROOT, LocalDateTime.now().format(timeFormat), b.temperature, l.statusThermal, b.charge,
            b.source, c.heat, if (c.goToSleep) "asleep" else "awake", c.brightness,
            frames?.let { "%.1f".format(java.util.Locale.ROOT, it.perSecond) } ?: "", frames?.lost ?: "",
        )
        Log.i("MiloCare", line)
        try {
            val folder = context.getExternalFilesDir(null) ?: return
            val file = File(folder, "history.csv")
            // About two weeks in each file; keeps the current one and the previous one.
            if (file.length() > 1_500_000) file.renameTo(File(folder, "history-previous.csv"))
            if (!file.exists()) file.writeText("time;battery_c;thermal_status;charge;power;heat;face;brightness;fps;dropped_5s\n")
            file.appendText(line + "\n")
        } catch (e: java.io.IOException) {
            Log.w("MiloCare", "could not write the history", e)
        }
    }

    /**
     * What happened in the routine, without names or sentences:
     * adb shell cat /sdcard/Android/data/io.github.hebertporto.milo/files/routine.csv
     */
    fun log(fact: String) {
        Log.i("MiloRoutine", fact)
        try {
            val file = File(context.getExternalFilesDir(null) ?: return, "routine.csv")
            if (file.length() > 500_000) file.delete()
            file.appendText("${LocalDateTime.now().format(timeFormat)};$fact\n")
        } catch (e: java.io.IOException) {
            Log.w("MiloRoutine", "could not write the log", e)
        }
    }
}

/** The face as Android's home screen. This is what makes the app open when the phone turns on. */
class HomeScreen(private val context: Context) {
    private val component = ComponentName(context, "io.github.hebertporto.milo.HomeScreen")

    val available get() = context.packageManager.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** True only after the person chooses the robot in Android's list. */
    val chosen get() = context.packageManager
        .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.packageName == context.packageName

    /** Offers the robot as the home screen and opens Android's list, where the person confirms. */
    fun offer() {
        change(PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Takes the robot off the list. Android returns to the manufacturer's home screen. */
    fun undo() = change(PackageManager.COMPONENT_ENABLED_STATE_DISABLED)

    private fun change(state: Int) =
        context.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
}
