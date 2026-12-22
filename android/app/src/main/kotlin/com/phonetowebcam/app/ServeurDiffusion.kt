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
    private val creerApercu: (largeur: Int, hauteur: Int) -> ApercuCamera?,
    /** Appelé avec un état ("attente", "connecte", "deconnecte", "erreur") et un détail. */
    private val surEtat: (etat: String, detail: Map<String, Any?>) -> Unit,
) {
    @Volatile private var actif = false
    private var ecoute: ServerSocket? = null
    @Volatile private var clientCourant: Socket? = null
    private var filEcoute: Thread? = null

    /** Caméra utilisée ("arriere" ou "avant"), gardée d'une connexion à l'autre. */
    @Volatile var camera: String = reglages.camera
        private set

    /** Aperçu affiché sur le téléphone, gardé d'une connexion à l'autre. */
    @Volatile private var apercuActif = reglages.apercu
    @Volatile private var captureCourante: CaptureEncodeur? = null

    fun activerApercu(actif: Boolean) {
        apercuActif = actif
        captureCourante?.activerApercu(actif)
    }

    /** Renvoie l'état « connecte » avec la texture actuelle (null hors connexion). */
    @Volatile private var resignaler: (() -> Unit)? = null

    /** Redonne un aperçu à la capture en cours, pour une interface qui vient de s'ouvrir. */
    fun rattacherApercu() {
        // L'ancienne interface l'avait coupé en disparaissant : on reprend le choix de l'utilisateur.
        apercuActif = Reglages.derniers(contexte)?.apercu ?: true
        val c = captureCourante ?: return
        // La création de la texture attend le fil principal : jamais depuis lui.
        Thread({ if (c.renouvelerApercu(apercuActif)) resignaler?.invoke() }, "ptw-apercu").start()
    }

    fun detacherApercu() { captureCourante?.retirerApercu() }

    /** Change de caméra pendant la connexion en cours (null hors connexion). */
    @Volatile private var basculerConnexion: ((String) -> Unit)? = null

    /**
     * Change de caméra sans arrêter la diffusion. Pendant une connexion, la capture est
     * redémarrée sur l'autre caméra (environ une demi-seconde sans image) et le PC est
     * prévenu ; sinon le choix sert à la prochaine connexion.
     */
    fun changerCamera(nouvelle: String) {
        if (nouvelle != "arriere" && nouvelle != "avant") return
        val basculer = basculerConnexion
        if (basculer == null) {
            camera = nouvelle
            return
        }
        // Ouvrir une caméra prend du temps : jamais sur le fil principal ni sur le fil de lecture.
        Thread({ basculer(nouvelle) }, "ptw-bascule").start()
    }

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
    }

    private fun boucleEcoute(serveur: ServerSocket) {
        while (actif) {
            surEtat("attente", mapOf("port" to reglages.port))
            val client = try {
                serveur.accept()
            } catch (e: IOException) {
                if (actif) surEtat("erreur", mapOf("message" to "écoute interrompue : ${e.message}", "fatal" to true))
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
        // Le PC envoie un PING par seconde. S'il se tait, le Wi-Fi est coupé ou il est parti : on
        // libère la place, sinon l'écriture resterait bloquée des minutes et le PC ne pourrait
        // pas revenir (un seul à la fois).
        client.soTimeout = SILENCE_MAX_MS

        // File d'envoi : l'encodeur ne doit jamais attendre le réseau.
        // Environ 250 ms de vidéo : au-delà, on jette et on repart d'une image clé.
        val file = ArrayBlockingQueue<Triple<ByteArray, Int, Long>>((reglages.ips / 4).coerceAtLeast(4))
        val attendreImageCle = AtomicBoolean(false)
        val refCapture = AtomicReference<CaptureEncodeur?>(null)
        var erreurCapture: String? = null

        val surImage = { donnees: ByteArray, drapeaux: Int, pts: Long ->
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
                        refCapture.get()?.let { it.reseauSature(); it.demanderImageCle() }
                    }
                }
            }
        val surErreur = { message: String ->
            erreurCapture = message
            surEtat("erreur", mapOf("message" to message))
            try { client.close() } catch (_: IOException) {}
        }
        fun creerCapture(cam: String, debit: Int) =
            CaptureEncodeur(contexte, reglages.copy(camera = cam, debit = debit, apercu = apercuActif),
                surImage, surErreur, creerApercu).also { captureCourante = it }
        fun signalerConnecte(c: CaptureEncodeur) = surEtat("connecte", mapOf(
            "pc" to "$nomPc (${client.inetAddress.hostAddress})",
            "largeur" to c.taille.width,
            "hauteur" to c.taille.height,
            "camera" to c.nomCamera,
            "texture" to c.apercu?.id,
            "angle" to if (c.apercu?.redressee == true) c.angleCapteur else 0,
        ))

        val capture = creerCapture(camera, reglages.debit)
        refCapture.set(capture)
        val verrouBascule = Any()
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
                put("controles", capture.controles())
            }
            synchronized(verrou) { Protocole.ecrire(sortie, Protocole.HELLO, hello.toString().toByteArray()) }
            signalerConnecte(capture)
            resignaler = { captureCourante?.let { signalerConnecte(it) } }

            // Changement de caméra : on arrête l'ancienne capture puis on démarre l'autre
            // (beaucoup de téléphones refusent deux caméras ouvertes à la fois). Le nouvel
            // encodeur commence par SPS/PPS et une image clé : le décodeur du PC suit seul.
            basculerConnexion = { nouvelle ->
                synchronized(verrouBascule) {
                    val ancienne = refCapture.get()
                    if (ancienne != null && ancienne.nomCamera != nouvelle && !client.isClosed) {
                        val debit = ancienne.debit
                        ancienne.arreter()
                        val suivante = creerCapture(nouvelle, debit)
                        refCapture.set(suivante)
                        try {
                            suivante.demarrer()
                            camera = suivante.nomCamera
                            Log.i(TAG, "caméra changée : ${suivante.nomCamera}")
                            synchronized(verrou) {
                                Protocole.ecrire(sortie, Protocole.STATUS,
                                    statut(suivante).toString().toByteArray())
                            }
                            signalerConnecte(suivante)
                        } catch (e: Exception) {
                            Log.w(TAG, "changement de caméra impossible", e)
                            surErreur("changement de caméra impossible : ${e.message}")
                        }
                    }
                }
            }

            // Fil de lecture : PING, KEYFRAME, CONFIG, et plus tard CONTROL.
            val lecteur = Thread({
                try {
                    while (true) {
                        val m = Protocole.lire(entree)
                        when (m.type) {
                            Protocole.PING -> synchronized(verrou) {
                                Protocole.ecrire(sortie, Protocole.PONG, m.contenu)
                            }
                            Protocole.KEYFRAME -> refCapture.get()?.demanderImageCle()
                            Protocole.CONTROL -> {
                                val o = try { JSONObject(String(m.contenu)) } catch (_: Exception) { null }
                                val cible = refCapture.get()
                                if (o != null && cible != null) {
                                    // Réponse une fois appliqué (sur le fil de la caméra), avec les valeurs retenues.
                                    cible.controler(o) {
                                        try {
                                            synchronized(verrou) {
                                                Protocole.ecrire(sortie, Protocole.STATUS,
                                                    statut(cible).toString().toByteArray())
                                            }
                                        } catch (_: IOException) {}
                                    }
                                }
                            }
                            Protocole.CONFIG -> {
                                val config = try { JSONObject(String(m.contenu)) } catch (_: Exception) { null }
                                val demande = config?.optInt("debit", 0) ?: 0
                                val cible = refCapture.get()
                                if (demande > 0 && cible != null) {
                                    val applique = cible.changerDebit(demande)
                                    Log.i(TAG, "débit demandé par le PC : ${applique / 1000} kbit/s")
                                    // Réponse immédiate pour que le PC affiche le débit réellement appliqué.
                                    synchronized(verrou) {
                                        Protocole.ecrire(sortie, Protocole.STATUS,
                                            statut(cible).toString().toByteArray())
                                    }
                                }
                                val cam = config?.optString("camera", "") ?: ""
                                if (cam.isNotEmpty()) changerCamera(cam)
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
                    refCapture.get()?.reseauFluide()
                }
                val maintenant = System.currentTimeMillis()
                if (maintenant - dernierStatut > 10_000) {
                    dernierStatut = maintenant
                    synchronized(verrou) {
                        val c = refCapture.get()
                        if (c != null) Protocole.ecrire(sortie, Protocole.STATUS, statut(c).toString().toByteArray())
                    }
                }
            }
            lecteur.interrupt()
        } finally {
            basculerConnexion = null
            captureCourante = null
            resignaler = null
            synchronized(verrouBascule) { refCapture.get()?.arreter() }
            if (actif && erreurCapture == null) surEtat("deconnecte", emptyMap())
        }
    }

    private fun statut(capture: CaptureEncodeur): JSONObject {
        val intent: Intent? = contexte.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val o = JSONObject()
        o.put("debit", capture.debit)
        o.put("camera", capture.nomCamera)
        o.put("largeur", capture.taille.width)
        o.put("hauteur", capture.taille.height)
        o.put("controles", capture.controles())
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

        /** Silence du PC au-delà duquel la connexion est considérée comme perdue. */
        private const val SILENCE_MAX_MS = 10_000
    }
}
