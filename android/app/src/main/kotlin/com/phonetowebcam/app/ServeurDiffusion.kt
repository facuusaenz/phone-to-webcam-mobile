package com.phonetowebcam.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Serveur TCP du téléphone. Le PC se connecte (en Wi-Fi directement, en USB via
 * `adb forward`), on échange les HELLO, puis on diffuse la caméra tant que le PC
 * reste connecté. Un seul PC à la fois.
 */
class ServeurDiffusion(
    private val contexte: Context,
    private val reglages: Reglages,
    /** Appelé avec un état ("attente", "connecte", "erreur", "arrete") et un détail. */
    private val surEtat: (etat: String, detail: Map<String, Any?>) -> Unit,
) {
    @Volatile private var actif = false
    private var ecoute: ServerSocket? = null
    @Volatile private var clientCourant: Socket? = null
    private var filEcoute: Thread? = null

    fun demarrer() {
        actif = true
        val serveur = ServerSocket()
        serveur.reuseAddress = true
        serveur.bind(InetSocketAddress(reglages.port))
        ecoute = serveur
        filEcoute = Thread({ boucleEcoute(serveur) }, "ptw-ecoute").apply { start() }
    }

    fun arreter() {
        actif = false
        try { clientCourant?.close() } catch (_: IOException) {}
        try { ecoute?.close() } catch (_: IOException) {}
        surEtat("arrete", emptyMap())
    }

    private fun boucleEcoute(serveur: ServerSocket) {
        while (actif) {
            surEtat("attente", mapOf("port" to reglages.port))
            val client = try {
                serveur.accept()
            } catch (e: IOException) {
                if (actif) surEtat("erreur", mapOf("message" to "écoute interrompue : ${e.message}"))
                return
            }
            clientCourant = client
            try {
                servir(client)
            } catch (e: Exception) {
                Log.i(TAG, "fin de connexion : ${e.message}")
            } finally {
                try { client.close() } catch (_: IOException) {}
                clientCourant = null
            }
        }
    }

    private fun servir(client: Socket) {
        client.tcpNoDelay = true
        // Petit tampon d'envoi : en Wi-Fi lent, un gros tampon garde des secondes de vidéo
        // en retard dans le système, et la file ci-dessous ne voit jamais la saturation.
        client.sendBufferSize = TAMPON_ENVOI
        val entree = DataInputStream(BufferedInputStream(client.getInputStream()))
        val sortie = BufferedOutputStream(client.getOutputStream(), 64 * 1024)
        val verrou = Any()

        client.soTimeout = 5000
        val premier = Protocole.lire(entree)
        if (premier.type != Protocole.HELLO) throw IOException("le PC n'a pas commencé par HELLO")
        val nomPc = try { JSONObject(String(premier.contenu)).optString("client", "PC") } catch (_: Exception) { "PC" }
        // Pas de délai de lecture ensuite : le PC envoie un PING par seconde, mais
        // une coupure est détectée de toute façon par l'écriture.
        client.soTimeout = 0

        // File d'envoi : l'encodeur ne doit jamais attendre le réseau.
        // Environ 250 ms de vidéo : au-delà, on jette et on repart d'une image clé.
        val file = ArrayBlockingQueue<Triple<ByteArray, Int, Long>>((reglages.ips / 4).coerceAtLeast(4))
        val attendreImageCle = AtomicBoolean(false)
        val refCapture = AtomicReference<CaptureEncodeur?>(null)
        var erreurCapture: String? = null

        val capture = CaptureEncodeur(contexte, reglages,
            surImage = { donnees, drapeaux, pts ->
                val estCle = drapeaux and Protocole.DRAPEAU_CLE != 0
                val estConfig = drapeaux and Protocole.DRAPEAU_CONFIG != 0
                if (attendreImageCle.get() && !estCle && !estConfig) {
                    // Saturation : on jette jusqu'à la prochaine image clé.
                } else {
                    if (estCle) attendreImageCle.set(false)
                    if (!file.offer(Triple(donnees, drapeaux, pts))) {
                        // Réseau trop lent : on vide la file et on repart d'une image clé
                        // plutôt que d'accumuler du retard.
                        file.clear()
                        attendreImageCle.set(true)
                        refCapture.get()?.demanderImageCle()
                    }
                }
            },
            surErreur = { message ->
                erreurCapture = message
                surEtat("erreur", mapOf("message" to message))
                try { client.close() } catch (_: IOException) {}
            })

        refCapture.set(capture)
        try {
            capture.demarrer()
            val hello = JSONObject().apply {
                put("proto", Protocole.VERSION)
                put("appareil", "${Build.MANUFACTURER} ${Build.MODEL}")
                put("systeme", "Android ${Build.VERSION.RELEASE}")
                put("camera", capture.nomCamera)
                put("largeur", capture.taille.width)
                put("hauteur", capture.taille.height)
                put("ips", reglages.ips)
                put("debit", reglages.debit)
                put("cameras", JSONArray(listOf("arriere", "avant")))
            }
            synchronized(verrou) { Protocole.ecrire(sortie, Protocole.HELLO, hello.toString().toByteArray()) }
            surEtat("connecte", mapOf(
                "pc" to "$nomPc (${client.inetAddress.hostAddress})",
                "largeur" to capture.taille.width,
                "hauteur" to capture.taille.height,
                "camera" to capture.nomCamera,
            ))

            // Fil de lecture : PING, KEYFRAME, CONFIG, et plus tard CONTROL.
            val lecteur = Thread({
                try {
                    while (true) {
                        val m = Protocole.lire(entree)
                        when (m.type) {
                            Protocole.PING -> synchronized(verrou) {
                                Protocole.ecrire(sortie, Protocole.PONG, m.contenu)
                            }
                            Protocole.KEYFRAME -> capture.demanderImageCle()
                            Protocole.CONFIG -> {
                                val config = try { JSONObject(String(m.contenu)) } catch (_: Exception) { null }
                                val demande = config?.optInt("debit", 0) ?: 0
                                if (demande > 0) {
                                    val applique = capture.changerDebit(demande)
                                    Log.i(TAG, "débit demandé par le PC : ${applique / 1000} kbit/s")
                                    // Réponse immédiate pour que le PC affiche le débit réellement appliqué.
                                    synchronized(verrou) {
                                        Protocole.ecrire(sortie, Protocole.STATUS,
                                            statut(capture.debit).toString().toByteArray())
                                    }
                                }
                            }
                            else -> {} // Pas encore géré : ignoré.
                        }
                    }
                } catch (_: IOException) {
                    try { client.close() } catch (_: IOException) {}
                }
            }, "ptw-lecture").apply { start() }

            // Boucle d'envoi vidéo + STATUS toutes les 10 secondes.
            var dernierStatut = 0L
            while (actif && !client.isClosed) {
                val image = file.poll(200, TimeUnit.MILLISECONDS)
                if (image != null) {
                    val (donnees, drapeaux, pts) = image
                    synchronized(verrou) {
                        Protocole.ecrire(sortie, Protocole.VIDEO, Protocole.enteteVideo(drapeaux, pts), donnees)
                    }
                }
                val maintenant = System.currentTimeMillis()
                if (maintenant - dernierStatut > 10_000) {
                    dernierStatut = maintenant
                    synchronized(verrou) {
                        Protocole.ecrire(sortie, Protocole.STATUS, statut(capture.debit).toString().toByteArray())
                    }
                }
            }
            lecteur.interrupt()
        } finally {
            capture.arreter()
            if (actif && erreurCapture == null) surEtat("deconnecte", emptyMap())
        }
    }

    private fun statut(debit: Int): JSONObject {
        val intent: Intent? = contexte.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val o = JSONObject()
        o.put("debit", debit)
        if (intent != null) {
            val niveau = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val echelle = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (niveau >= 0 && echelle > 0) o.put("batterie", niveau * 100 / echelle)
            val etat = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            o.put("en_charge", etat == BatteryManager.BATTERY_STATUS_CHARGING || etat == BatteryManager.BATTERY_STATUS_FULL)
            val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (temp != Int.MIN_VALUE) o.put("temperature", temp / 10.0)
        }
        return o
    }

    companion object {
        private const val TAG = "PhoneToWebcam"
        /** Tampon d'envoi TCP : environ 130 ms de vidéo à 4 Mbit/s. */
        private const val TAMPON_ENVOI = 64 * 1024
    }
}
