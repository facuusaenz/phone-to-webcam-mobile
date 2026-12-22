package com.phonetowebcam.app

/**
 * Suit ce que le réseau peut porter : le débit baisse de moitié quand la file d'envoi déborde,
 * puis remonte doucement jusqu'au débit voulu. Sans cela, un Wi-Fi qui faiblit reste saturé,
 * le téléphone ne joint plus la box et Android finit par couper le Wi-Fi.
 *
 * Les méthodes renvoient le débit à appliquer, ou null s'il ne change pas. Temps en ms.
 */
class RegulateurDebit(voulu: Int) {
    private var voulu = voulu
    private var actuel = voulu
    private var derniereBaisse = 0L
    private var derniereHausse = 0L

    /** Nouveau choix de l'utilisateur ou du PC. */
    @Synchronized fun choisir(debit: Int) {
        voulu = debit
        actuel = debit
    }

    @Synchronized fun sature(maintenant: Long): Int? {
        val espacee = maintenant - derniereBaisse >= ENTRE_BAISSES
        if (!espacee && derniereBaisse != 0L) return null
        derniereBaisse = maintenant
        val plancher = minOf(PLANCHER, voulu)
        if (actuel <= plancher) return null
        actuel = maxOf(plancher, actuel / 2)
        return actuel
    }

    @Synchronized fun fluide(maintenant: Long): Int? {
        if (actuel >= voulu || maintenant - derniereBaisse < CALME || maintenant - derniereHausse < ENTRE_HAUSSES) return null
        derniereHausse = maintenant
        actuel = minOf(voulu, actuel + actuel / 4)
        return actuel
    }

    private companion object {
        const val PLANCHER = 500_000
        const val ENTRE_BAISSES = 1_000L
        const val CALME = 8_000L
        const val ENTRE_HAUSSES = 3_000L
    }
}
