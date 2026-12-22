package com.phonetowebcam.app

import android.content.Context
import org.json.JSONException
import org.json.JSONObject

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
    /** Montrer sur le téléphone la vidéo envoyée. */
    val apercu: Boolean = true,
) {
    fun versMap(): Map<String, Any> = mapOf(
        "camera" to camera,
        "largeur" to largeur,
        "hauteur" to hauteur,
        "ips" to ips,
        "debit" to debit,
        "port" to port,
        "apercu" to apercu,
    )

    /** Garde ces réglages pour le prochain lancement de l'application. */
    fun enregistrer(contexte: Context) {
        contexte.getSharedPreferences(FICHIER, Context.MODE_PRIVATE).edit()
            .putString(CLE, JSONObject(versMap()).toString()).apply()
    }

    companion object {
        private const val FICHIER = "reglages"
        private const val CLE = "derniers"

        /** Réglages de la dernière diffusion, ou null. */
        fun derniers(contexte: Context): Reglages? {
            val texte = contexte.getSharedPreferences(FICHIER, Context.MODE_PRIVATE).getString(CLE, null)
                ?: return null
            return try {
                val o = JSONObject(texte)
                depuis(o.keys().asSequence().associateWith { o.get(it) })
            } catch (_: JSONException) {
                null
            }
        }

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
                apercu = args["apercu"] as? Boolean ?: d.apercu,
            )
        }
    }
}
