package com.phonetowebcam.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import io.flutter.view.TextureRegistry

/**
 * Garde la diffusion en marche quand l'application n'est plus à l'écran ou que le téléphone
 * est verrouillé. Android exige pour cela un service de premier plan de type « camera »,
 * démarré pendant que l'application est visible, et une notification.
 *
 * Tout ce qui est ici tourne sur le fil principal, sauf mention contraire.
 */
class ServiceDiffusion : Service() {
    private val principal = Handler(Looper.getMainLooper())
    private var serveur: ServeurDiffusion? = null
    private var annonce: AnnonceMdns? = null
    private val verrousWifi = mutableListOf<WifiManager.WifiLock>()
    private var verrouProcesseur: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ARRETER) {
            arreterDiffusion()
            return START_NOT_STICKY
        }
        val demande = enAttente
        enAttente = null
        try {
            passerAuPremierPlan()
            if (demande == null) {
                stopSelf()
                return START_NOT_STICKY
            }
            liberer()
            courant = this
            lancer(demande.reglages)
            demande.suite(null)
        } catch (e: Exception) {
            Log.w(TAG, "démarrage impossible", e)
            liberer()
            fermer()
            demande?.suite?.invoke(e)
        }
        return START_NOT_STICKY
    }

    private fun lancer(reglages: Reglages) {
        val creerApercu = { largeur: Int, hauteur: Int ->
            textures?.let { ApercuCamera.creer(it, principal, largeur, hauteur) }
        }
        lateinit var s: ServeurDiffusion
        s = ServeurDiffusion(applicationContext, reglages, creerApercu) { etat, detail ->
            // Un ancien serveur peut encore parler pendant qu'il se ferme : on l'ignore.
            principal.post { if (serveur === s) surEtat(etat, detail) }
        }
        serveur = s
        s.demarrer()
        annonce = AnnonceMdns(applicationContext).also { it.annoncer(reglages.port) }
        prendreVerrous()
    }

    private fun surEtat(etat: String, detail: Map<String, Any?>) {
        publier(mapOf("etat" to etat) + detail)
        if (detail["fatal"] == true) {
            liberer()
            fermer()
            return
        }
        notifications().notify(ID_NOTIFICATION, notification(etat == "connecte"))
    }

    fun arreterDiffusion() {
        liberer()
        publier(mapOf("etat" to "arrete"))
        fermer()
    }

    private fun fermer() {
        dernierEtat = null
        if (courant === this) courant = null
        @Suppress("DEPRECATION") // stopForeground(int) n'existe que depuis Android 7 (API 24).
        stopForeground(true)
        stopSelf()
    }

    private fun liberer() {
        annonce?.retirer(); annonce = null
        val s = serveur
        serveur = null
        s?.arreter()
        verrousWifi.forEach { if (it.isHeld) it.release() }
        verrousWifi.clear()
        verrouProcesseur?.let { if (it.isHeld) it.release() }; verrouProcesseur = null
    }

    /** L'utilisateur a balayé l'application hors des applications récentes : il veut la fermer. */
    override fun onTaskRemoved(rootIntent: Intent?) = arreterDiffusion()

    override fun onDestroy() {
        liberer()
        if (courant === this) { courant = null; dernierEtat = null }
        super.onDestroy()
    }

    /**
     * Sans verrou Wi-Fi, Android met la puce en économie d'énergie : la vidéo arrive par
     * à-coups, avec des centaines de ms de retard. Le mode « faible latence » n'agit qu'avec
     * l'écran allumé ; « haute performance » prend le relais écran éteint, mais Android 14 et
     * plus récents l'ignorent. Le verrou du
     * processeur évite que le téléphone s'endorme une fois verrouillé.
     */
    @Suppress("DEPRECATION")
    private fun prendreVerrous() {
        (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.let { wifi ->
            val modes = mutableListOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) modes += WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            for (mode in modes) {
                verrousWifi += wifi.createWifiLock(mode, "phone-to-webcam:$mode").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
        val energie = getSystemService(Context.POWER_SERVICE) as PowerManager
        verrouProcesseur = energie.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phone-to-webcam:diffusion").apply {
            setReferenceCounted(false)
            acquire() // Rendu dans liberer(), à l'arrêt de la diffusion.
        }
    }

    private fun notifications() = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun passerAuPremierPlan() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notifications().createNotificationChannel(
                NotificationChannel(CANAL, "Diffusion en cours", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Visible tant que la caméra peut être envoyée au PC"
                    setShowBadge(false)
                },
            )
        }
        val n = notification(connecte = false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(ID_NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(ID_NOTIFICATION, n)
        }
    }

    private fun notification(connecte: Boolean): Notification {
        val ouvrir = PendingIntent.getActivity(
            this, 0,
            // Même intention que le lanceur : sinon l'application apparaît deux fois dans les récentes.
            Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val arreter = PendingIntent.getService(
            this, 1,
            Intent(this, ServiceDiffusion::class.java).setAction(ACTION_ARRETER),
            PendingIntent.FLAG_IMMUTABLE,
        )
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CANAL)
        else Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        @Suppress("DEPRECATION")
        return b
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.fond_icone))
            .setContentTitle(if (connecte) "Caméra en direct sur le PC" else "En attente du PC")
            .setContentText(
                if (connecte) "La vidéo continue, même téléphone verrouillé."
                else "La caméra démarrera dès que le PC se connecte.",
            )
            .setContentIntent(ouvrir)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, "Arrêter", arreter).build())
            .build()
    }

    private class Demande(val reglages: Reglages, val suite: (Exception?) -> Unit)

    /** Lien avec l'activité : même processus, tout sur le fil principal. */
    companion object {
        private const val TAG = "PhoneToWebcam"
        private const val CANAL = "diffusion"
        private const val ID_NOTIFICATION = 47470
        private const val ACTION_ARRETER = "com.phonetowebcam.app.ARRETER"

        private var courant: ServiceDiffusion? = null
        private var enAttente: Demande? = null

        /** Dernier état publié, pour une interface qui s'ouvre pendant la diffusion. */
        private var dernierEtat: Map<String, Any?>? = null

        /** Reçoit les changements d'état tant que l'interface existe. */
        var ecouteur: ((Map<String, Any?>) -> Unit)? = null
            set(valeur) {
                field = valeur
                dernierEtat?.let { valeur?.invoke(it) }
            }

        /** Textures de l'interface ; null quand l'activité n'existe plus. Lu par d'autres fils. */
        @Volatile private var textures: TextureRegistry? = null

        val serveur: ServeurDiffusion? get() = courant?.serveur

        private fun publier(etat: Map<String, Any?>) {
            dernierEtat = etat
            ecouteur?.invoke(etat)
        }

        /** [suite] reçoit null si la diffusion a démarré, sinon l'erreur. */
        fun demarrer(contexte: Context, reglages: Reglages, suite: (Exception?) -> Unit) {
            enAttente = Demande(reglages, suite)
            val intent = Intent(contexte, ServiceDiffusion::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) contexte.startForegroundService(intent)
                else contexte.startService(intent)
            } catch (e: Exception) {
                enAttente = null
                suite(e)
            }
        }

        fun arreter() { courant?.arreterDiffusion() }

        /** Une interface s'ouvre. Si la diffusion est en cours, elle retrouve son aperçu. */
        fun attacher(t: TextureRegistry) {
            textures = t
            serveur?.rattacherApercu()
        }

        /** L'interface disparaît : la caméra ne doit plus dessiner dans ses textures. */
        fun detacher(t: TextureRegistry) {
            if (textures !== t) return // Une nouvelle activité a déjà pris la place.
            textures = null
            ecouteur = null
            dernierEtat = dernierEtat?.plus("texture" to null)
            serveur?.detacherApercu()
        }
    }
}
