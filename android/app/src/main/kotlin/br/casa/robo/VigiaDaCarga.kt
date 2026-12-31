package br.casa.robo

/**
 * Notices the charge dropping even with the cable in: weak charger, bad cable or USB port.
 * Compares with the highest charge since the cable went in. Knows nothing of Android.
 */
class VigiaDaCarga {
    private var maior: Int? = null
    private var menor = 100
    private var avisadaEm: Int? = null

    /** True while the charge is dropping on the charger: the screen shows it. */
    var caindo = false
        private set

    fun ver(carga: Int, naTomada: Boolean) {
        if (carga < 0) return
        if (!naTomada) { maior = null; avisadaEm = null; caindo = false; return }
        val m = maior
        if (m == null || carga > m) { maior = carga; menor = carga; caindo = false; avisadaEm = null; return }
        menor = minOf(menor, carga)
        when {
            // It really went up again: starts comparing from here.
            carga >= menor + SUBIU -> { maior = carga; menor = carga; caindo = false; avisadaEm = null }
            m - carga >= CAIU -> caindo = true
        }
    }

    /** What to say now, or nothing. Speaks once, and again only every [DE_NOVO] points lost. The answer counts as said. */
    fun avisar(carga: Int): String? {
        if (!caindo || avisadaEm?.let { it - carga < DE_NOVO } == true) return null
        avisadaEm = carga
        return "My battery is going down, even though I'm plugged in. It's at $carga percent. Can someone check my charger, please?"
    }

    companion object {
        /** Less than this may just be the meter wavering, or an hour of heavy use. */
        const val CAIU = 5
        const val SUBIU = 2
        const val DE_NOVO = 15
    }
}
