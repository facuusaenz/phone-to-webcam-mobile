package com.phonecam.phonecam

/** Réglages de diffusion choisis dans l'interface Flutter. */
data class Reglages(
    /** "arriere" ou "avant". */
    val camera: String = "arriere",
    val largeur: Int = 1280,
    val hauteur: Int = 720,
    val ips: Int = 30,
    /** Débit cible en bits par seconde. */
    val debit: Int = 4_000_000,
    val port: Int = Protocole.PORT_PAR_DEFAUT,
) {
    companion object {
        fun depuis(args: Map<*, *>?): Reglages {
            val d = Reglages()
            if (args == null) return d
            return Reglages(
                camera = args["camera"] as? String ?: d.camera,
                largeur = (args["largeur"] as? Number)?.toInt() ?: d.largeur,
                hauteur = (args["hauteur"] as? Number)?.toInt() ?: d.hauteur,
                ips = (args["ips"] as? Number)?.toInt() ?: d.ips,
                debit = (args["debit"] as? Number)?.toInt() ?: d.debit,
                port = (args["port"] as? Number)?.toInt() ?: d.port,
            )
        }
    }
}
