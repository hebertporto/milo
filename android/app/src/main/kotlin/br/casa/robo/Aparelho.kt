package br.casa.robo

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
import br.casa.robo.conversa.Rede
import br.casa.robo.conversa.Sistema
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Reads the phone's state and keeps the history. Changes no setting. */
class Aparelho(private val contexto: Context) {
    data class Bateria(val temperatura: Float, val carga: Int, /** wall, usb, wireless or none. */ val fonte: String) { val naTomada get() = fonte != "nenhuma" }

    // Android's toString omits the seconds when they are zero.
    private val formatoDaHora = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    private val energia = contexto.getSystemService(PowerManager::class.java)

    fun bateria(): Bateria {
        val i = contexto.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val decimos = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        return Bateria(
            // Zero is the answer of a sensor that does not know: indoors it is never zero degrees.
            temperatura = if (decimos == 0) Float.NaN else decimos / 10f,
            carga = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1,
            fonte = when (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) {
                0 -> "nenhuma"
                BatteryManager.BATTERY_PLUGGED_AC -> "parede"
                BatteryManager.BATTERY_PLUGGED_USB -> "usb"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "sem fio"
                else -> "outra"
            },
        )
    }

    /** What Milo tells about himself. The network name is left out: Android 10 only shows it to apps that can see location. */
    fun sistema(perdendoCarga: Boolean): Sistema {
        val b = bateria()
        val redes = contexto.getSystemService(ConnectivityManager::class.java)
        val r = redes?.getNetworkCapabilities(redes.activeNetwork)
        val som = contexto.getSystemService(AudioManager::class.java)
        val disco = StatFs(contexto.filesDir.path)
        return Sistema(
            carga = b.carga.takeIf { it in 0..100 }, ligado = b.naTomada, perdendoCarga = perdendoCarga && b.naTomada, temperatura = b.temperatura.takeUnless { it.isNaN() },
            rede = when {
                redes == null -> null
                r == null -> Rede.NENHUMA
                r.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Rede.WIFI
                r.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Rede.CELULAR
                else -> Rede.OUTRA
            },
            // VALIDATED: Android checked that the internet answers, not just that there is Wi-Fi.
            internet = r?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            sinal = r?.signalStrength?.takeIf { it in -120..-1 },
            livreGb = (disco.availableBytes / 1_000_000_000).toInt(), totalGb = (disco.totalBytes / 1_000_000_000).toInt(),
            volume = som?.run { getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) },
            versao = contexto.packageManager.getPackageInfo(contexto.packageName, 0).versionName.orEmpty(),
            celular = if (Build.MODEL.startsWith("SM-G965")) "Samsung Galaxy S9 Plus" else "${Build.MANUFACTURER} ${Build.MODEL}",
            android = Build.VERSION.RELEASE,
        )
    }

    fun leitura(b: Bateria) = Leitura(
        temperatura = b.temperatura,
        statusTermico = energia.currentThermalStatus,
        minutoDoDia = LocalTime.now().let { it.hour * 60 + it.minute },
        agoraMs = SystemClock.elapsedRealtime(),
    )

    /**
     * One line per minute, to review a whole day later:
     * adb shell cat /sdcard/Android/data/br.casa.robo/files/historico.csv
     */
    fun anotar(l: Leitura, b: Bateria, c: Cuidado, quadros: MedidorDeQuadros.Resumo?) {
        val linha = "%s;%.1f;%d;%d;%s;%s;%s;%.2f;%s;%s".format(
            java.util.Locale.ROOT, LocalDateTime.now().format(formatoDaHora), b.temperatura, l.statusTermico, b.carga,
            b.fonte, c.calor, if (c.dormir) "dormindo" else "acordado", c.brilho,
            quadros?.let { "%.1f".format(java.util.Locale.ROOT, it.porSegundo) } ?: "", quadros?.perdidos ?: "",
        )
        Log.i("RoboCuidado", linha)
        try {
            val pasta = contexto.getExternalFilesDir(null) ?: return
            val arquivo = File(pasta, "historico.csv")
            // About two weeks in each file; keeps the current one and the previous one.
            if (arquivo.length() > 1_500_000) arquivo.renameTo(File(pasta, "historico-anterior.csv"))
            if (!arquivo.exists()) arquivo.writeText("hora;bateria_c;status_termico;carga;energia;calor;rosto;brilho;fps;perdidos_5s\n")
            arquivo.appendText(linha + "\n")
        } catch (e: java.io.IOException) {
            Log.w("RoboCuidado", "não deu para anotar o histórico", e)
        }
    }

    /**
     * What happened in the routine, without names or sentences:
     * adb shell cat /sdcard/Android/data/br.casa.robo/files/rotina.csv
     */
    fun registrar(fato: String) {
        Log.i("RoboRotina", fato)
        try {
            val arquivo = File(contexto.getExternalFilesDir(null) ?: return, "rotina.csv")
            if (arquivo.length() > 500_000) arquivo.delete()
            arquivo.appendText("${LocalDateTime.now().format(formatoDaHora)};$fato\n")
        } catch (e: java.io.IOException) {
            Log.w("RoboRotina", "não deu para registrar", e)
        }
    }
}

/** The face as Android's home screen. This is what makes the app open when the phone turns on. */
class TelaInicial(private val contexto: Context) {
    private val componente = ComponentName(contexto, "br.casa.robo.TelaInicial")

    val disponivel get() = contexto.packageManager.getComponentEnabledSetting(componente) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** True only after the person chooses the robot in Android's list. */
    val escolhida get() = contexto.packageManager
        .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.packageName == contexto.packageName

    /** Offers the robot as the home screen and opens Android's list, where the person confirms. */
    fun oferecer() {
        mudar(PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        contexto.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Takes the robot off the list. Android returns to the manufacturer's home screen. */
    fun desfazer() = mudar(PackageManager.COMPONENT_ENABLED_STATE_DISABLED)

    private fun mudar(estado: Int) =
        contexto.packageManager.setComponentEnabledSetting(componente, estado, PackageManager.DONT_KILL_APP)
}
