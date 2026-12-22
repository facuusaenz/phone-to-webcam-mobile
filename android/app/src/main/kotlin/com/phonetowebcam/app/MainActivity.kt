package com.phonetowebcam.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import io.flutter.view.TextureRegistry
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Pont entre l'interface Flutter et le code natif de diffusion.
 *  - canal de méthodes "phone_to_webcam/diffusion" : demarrer, arreter, changerCamera,
 *    adresses, derniersReglages, assombrir, apercu
 *  - canal d'événements "phone_to_webcam/etat" : changements d'état de la diffusion
 */
class MainActivity : FlutterActivity() {
    private val principal = Handler(Looper.getMainLooper())
    private var serveur: ServeurDiffusion? = null
    private var annonce: AnnonceMdns? = null
    private var verrouWifi: WifiManager.WifiLock? = null
    private var textures: TextureRegistry? = null
    private var puitsEtat: EventChannel.EventSink? = null
    private var resultatPermission: ((Boolean) -> Unit)? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        textures = flutterEngine.renderer
        val messager = flutterEngine.dartExecutor.binaryMessenger

        EventChannel(messager, "phone_to_webcam/etat").setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) { puitsEtat = events }
            override fun onCancel(arguments: Any?) { puitsEtat = null }
        })

        MethodChannel(messager, "phone_to_webcam/diffusion").setMethodCallHandler { appel, resultat ->
            when (appel.method) {
                "demarrer" -> {
                    val reglages = Reglages.depuis(appel.arguments as? Map<*, *>)
                    demanderCamera { accordee ->
                        if (!accordee) {
                            resultat.error("permission", "L'accès à la caméra a été refusé", null)
                        } else {
                            try {
                                demarrer(reglages)
                                reglages.enregistrer(applicationContext)
                                resultat.success(null)
                            } catch (e: Exception) {
                                resultat.error("demarrage", e.message ?: e.toString(), null)
                            }
                        }
                    }
                }
                "arreter" -> { arreter(); resultat.success(null) }
                "changerCamera" -> {
                    (appel.arguments as? String)?.let { serveur?.changerCamera(it) }
                    resultat.success(null)
                }
                "derniersReglages" -> resultat.success(Reglages.derniers(applicationContext)?.versMap())
                "assombrir" -> { assombrir(appel.arguments == true); resultat.success(null) }
                "apercu" -> {
                    val actif = appel.argument<Boolean>("actif") != false
                    serveur?.activerApercu(actif)
                    if (appel.argument<Boolean>("retenir") == true) {
                        Reglages.derniers(applicationContext)?.copy(apercu = actif)?.enregistrer(applicationContext)
                    }
                    resultat.success(null)
                }
                "adresses" -> resultat.success(adressesIp())
                else -> resultat.notImplemented()
            }
        }
    }

    private fun demarrer(reglages: Reglages) {
        arreter()
        val creerApercu = { largeur: Int, hauteur: Int ->
            textures?.let { ApercuCamera.creer(it, principal, largeur, hauteur) }
        }
        val s = ServeurDiffusion(applicationContext, reglages, creerApercu) { etat, detail ->
            principal.post { puitsEtat?.success(mapOf("etat" to etat) + detail) }
        }
        s.demarrer()
        serveur = s
        annonce = AnnonceMdns(applicationContext).also { it.annoncer(reglages.port) }
        // L'écran reste allumé pendant la diffusion (pas encore de service en arrière-plan).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prendreVerrouWifi()
    }

    /**
     * Sans verrou, Android met le Wi-Fi en économie d'énergie : les paquets attendent
     * le réveil de la puce et la vidéo arrive par à-coups, avec des centaines de ms de retard.
     */
    @Suppress("DEPRECATION") // WIFI_MODE_FULL_HIGH_PERF reste le seul choix avant Android 10.
    private fun prendreVerrouWifi() {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        verrouWifi = wifi.createWifiLock(mode, "phone-to-webcam").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    /** Luminosité de cette fenêtre seulement : le réglage du téléphone n'est pas touché. */
    private fun assombrir(actif: Boolean) {
        window.attributes = window.attributes.apply {
            screenBrightness = if (actif) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    private fun arreter() {
        annonce?.retirer(); annonce = null
        serveur?.arreter(); serveur = null
        verrouWifi?.let { if (it.isHeld) it.release() }; verrouWifi = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onDestroy() {
        arreter()
        super.onDestroy()
    }

    private fun demanderCamera(suite: (Boolean) -> Unit) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            suite(true); return
        }
        resultatPermission = suite
        requestPermissions(arrayOf(Manifest.permission.CAMERA), CODE_PERMISSION)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, resultats: IntArray) {
        super.onRequestPermissionsResult(code, permissions, resultats)
        if (code == CODE_PERMISSION) {
            val accordee = resultats.isNotEmpty() && resultats[0] == PackageManager.PERMISSION_GRANTED
            resultatPermission?.invoke(accordee)
            resultatPermission = null
        }
    }

    /** Adresses IPv4 du téléphone (Wi-Fi, point d'accès, partage USB), à afficher pour la saisie manuelle. */
    private fun adressesIp(): List<String> =
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .map { it.hostAddress ?: "" }
            .filter { it.isNotEmpty() }

    companion object { private const val CODE_PERMISSION = 4747 }
}
