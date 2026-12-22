package com.phonetowebcam.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import io.flutter.view.TextureRegistry
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Pont entre l'interface Flutter et la diffusion, qui vit dans [ServiceDiffusion] et
 * continue sans cette activité.
 *  - canal de méthodes "phone_to_webcam/diffusion" : demarrer, arreter, changerCamera,
 *    adresses, derniersReglages, assombrir, apercu
 *  - canal d'événements "phone_to_webcam/etat" : changements d'état de la diffusion
 */
class MainActivity : FlutterActivity() {
    private var textures: TextureRegistry? = null
    private var resultatPermission: ((Boolean) -> Unit)? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        textures = flutterEngine.renderer.also { ServiceDiffusion.attacher(it) }
        val messager = flutterEngine.dartExecutor.binaryMessenger

        EventChannel(messager, "phone_to_webcam/etat").setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                // Reçoit aussitôt l'état d'une diffusion déjà en cours, et plus tard un arrêt
                // demandé depuis la notification.
                ServiceDiffusion.ecouteur = {
                    events?.success(it)
                    garderEcranAllume(ServiceDiffusion.serveur != null)
                }
            }
            override fun onCancel(arguments: Any?) { ServiceDiffusion.ecouteur = null }
        })

        MethodChannel(messager, "phone_to_webcam/diffusion").setMethodCallHandler { appel, resultat ->
            when (appel.method) {
                "demarrer" -> {
                    val reglages = Reglages.depuis(appel.arguments as? Map<*, *>)
                    demanderCamera { accordee ->
                        if (!accordee) {
                            resultat.error("permission", "L'accès à la caméra a été refusé", null)
                        } else {
                            ServiceDiffusion.demarrer(applicationContext, reglages) { erreur ->
                                if (erreur == null) {
                                    reglages.enregistrer(applicationContext)
                                    resultat.success(null)
                                } else {
                                    resultat.error("demarrage", erreur.message ?: erreur.toString(), null)
                                }
                            }
                        }
                    }
                }
                "arreter" -> { ServiceDiffusion.arreter(); resultat.success(null) }
                "changerCamera" -> {
                    (appel.arguments as? String)?.let { ServiceDiffusion.serveur?.changerCamera(it) }
                    resultat.success(null)
                }
                "derniersReglages" -> resultat.success(Reglages.derniers(applicationContext)?.versMap())
                "assombrir" -> { assombrir(appel.arguments == true); resultat.success(null) }
                "apercu" -> {
                    val actif = appel.argument<Boolean>("actif") != false
                    ServiceDiffusion.serveur?.activerApercu(actif)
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

    /** Tant que l'application est à l'écran ; le bouton de verrouillage marche toujours. */
    private fun garderEcranAllume(actif: Boolean) {
        if (actif) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Luminosité de cette fenêtre seulement : le réglage du téléphone n'est pas touché. */
    private fun assombrir(actif: Boolean) {
        window.attributes = window.attributes.apply {
            screenBrightness = if (actif) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    /**
     * La touche Retour met l'application en arrière-plan au lieu de la détruire, ce que Flutter
     * ferait : l'aperçu revient aussitôt et la vidéo n'a pas de coupure.
     */
    override fun popSystemNavigator(): Boolean = moveTaskToBack(true)

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        // Avant la destruction du moteur Flutter, qui libère les textures.
        textures?.let { ServiceDiffusion.detacher(it) }
        textures = null
        super.cleanUpFlutterEngine(flutterEngine)
    }

    /**
     * Demande la caméra, et les notifications depuis Android 13 pour pouvoir arrêter la
     * diffusion sans rouvrir l'application. Seule la caméra est indispensable.
     */
    private fun demanderCamera(suite: (Boolean) -> Unit) {
        val manquantes = buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (manquantes.isEmpty()) {
            suite(true)
            return
        }
        resultatPermission = suite
        requestPermissions(manquantes.toTypedArray(), CODE_PERMISSION)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, resultats: IntArray) {
        super.onRequestPermissionsResult(code, permissions, resultats)
        if (code == CODE_PERMISSION) {
            val accordee = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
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
