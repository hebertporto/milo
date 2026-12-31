package io.github.hebertporto.milo

/**
 * Notices the charge dropping even with the cable in: weak charger, bad cable or USB port.
 * Compares with the highest charge since the cable went in. Knows nothing of Android.
 */
class ChargeWatcher {
    private var largest: Int? = null
    private var smallest = 100
    private var notifiedAt: Int? = null

    /** True while the charge is dropping on the charger: the screen shows it. */
    var falling = false
        private set

    fun see(charge: Int, pluggedIn: Boolean) {
        if (charge < 0) return
        if (!pluggedIn) { largest = null; notifiedAt = null; falling = false; return }
        val m = largest
        if (m == null || charge > m) { largest = charge; smallest = charge; falling = false; notifiedAt = null; return }
        smallest = minOf(smallest, charge)
        when {
            // It really went up again: starts comparing from here.
            charge >= smallest + CLIMBED -> { largest = charge; smallest = charge; falling = false; notifiedAt = null }
            m - charge >= FELL -> falling = true
        }
    }

    /** What to say now, or nothing. Speaks once, and again only every [AGAIN] points lost. The answer counts as said. */
    fun notify(charge: Int): String? {
        if (!falling || notifiedAt?.let { it - charge < AGAIN } == true) return null
        notifiedAt = charge
        return "My battery is going down, even though I'm plugged in. It's at $charge percent. Can someone check my charger, please?"
    }

    companion object {
        /** Less than this may just be the meter wavering, or an hour of heavy use. */
        const val FELL = 5
        const val CLIMBED = 2
        const val AGAIN = 15
    }
}
