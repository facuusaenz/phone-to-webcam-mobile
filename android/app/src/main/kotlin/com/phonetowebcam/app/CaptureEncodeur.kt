package com.phonetowebcam.app

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.view.Surface
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Ouvre la caméra avec Camera2 et envoie les images directement dans l'encodeur
 * matériel H.264 (MediaCodec, entrée par Surface). Les images ne passent jamais par Dart.
 *
 * [surImage] reçoit chaque image encodée au format Annex B, avec ses drapeaux
 * (voir [Protocole.DRAPEAU_CLE]) et son horodatage en µs.
 */
class CaptureEncodeur(
    private val contexte: Context,
    private val reglages: Reglages,
    private val surImage: (donnees: ByteArray, drapeaux: Int, ptsUs: Long) -> Unit,
    private val surErreur: (String) -> Unit,
    /** Crée la texture d'aperçu à la taille donnée (null : pas d'aperçu possible). */
    private val creerApercu: (largeur: Int, hauteur: Int) -> ApercuCamera? = { _, _ -> null },
) {
    private val fil = HandlerThread("ptw-camera").apply { start() }
    private val gestionnaire = Handler(fil.looper)

    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var encodeur: MediaCodec? = null
    private var surfaceEntree: Surface? = null

    /** SPS et PPS, renvoyés devant chaque image clé pour qu'un décodeur puisse démarrer à tout moment. */
    @Volatile private var configCodec: ByteArray? = null

    // Contrôles de la caméra (CONTROL), appliqués à la requête répétée.
    private var requete: CaptureRequest.Builder? = null
    private var caracteristiques: CameraCharacteristics? = null
    @Volatile private var zoom = 1f
    @Volatile private var lampe = false
    @Volatile private var exposition = 0
    @Volatile private var focusContinu = true
    private var zoomMax = 1f
    private var lampeDisponible = false
    private var expositionPlage = Range(0, 0)
    private var expositionPas = 0f
    @Volatile private var arrete = false

    /** Texture d'aperçu, toujours dans la session ; [apercuActif] dit si la caméra y dessine. */
    @Volatile var apercu: ApercuCamera? = null
        private set
    @Volatile private var apercuActif = reglages.apercu
    private var apercuDansSession = false
    private var tailleApercu = Size(reglages.largeur, reglages.hauteur)
    private var plageIps: Range<Int>? = null

    /** Angle du capteur, pour annuler le redressement fait par Flutter sur d'anciens Android. */
    var angleCapteur = 0
        private set

    /** Taille réellement utilisée (peut différer de la taille demandée). */
    var taille: Size = Size(reglages.largeur, reglages.hauteur)
        private set

    var nomCamera: String = reglages.camera
        private set

    @SuppressLint("MissingPermission") // La permission est vérifiée par MainActivity avant le démarrage.
    fun demarrer() {
        val gestionnaireCamera = contexte.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val idCamera = choisirCamera(gestionnaireCamera)
        val caracteristiques = gestionnaireCamera.getCameraCharacteristics(idCamera)
        lireCapacites(caracteristiques)
        val carte = caracteristiques.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: throw IllegalStateException("caméra sans configuration de flux")
        taille = choisirTaille(carte.getOutputSizes(MediaCodec::class.java) ?: emptyArray())
        val plageIps = choisirPlageIps(
            caracteristiques.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        )

        angleCapteur = caracteristiques.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        tailleApercu = choisirTailleApercu(carte.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray())
        this.plageIps = plageIps
        apercu = creerApercu(tailleApercu.width, tailleApercu.height)

        val enc = creerEncodeur()
        encodeur = enc
        val surface = enc.createInputSurface()
        surfaceEntree = surface
        enc.start()

        gestionnaireCamera.openCamera(idCamera, object : CameraDevice.StateCallback() {
            override fun onOpened(c: CameraDevice) {
                if (arrete) { c.close(); return }
                camera = c
                demarrerSession(c, surface, plageIps)
            }

            override fun onDisconnected(c: CameraDevice) {
                c.close()
                surErreur("caméra déconnectée (utilisée par une autre application ?)")
            }

            override fun onError(c: CameraDevice, erreur: Int) {
                c.close()
                surErreur("erreur caméra $erreur")
            }
        }, gestionnaire)
    }

    /**
     * Montre ou cache l'aperçu. La session ne change pas, seulement la requête répétée :
     * la vidéo envoyée au PC n'est pas interrompue.
     */
    fun activerApercu(actif: Boolean) {
        apercuActif = actif
        gestionnaire.post {
            try {
                appliquerControles()
            } catch (e: Exception) {
                Log.w(TAG, "changement d'aperçu refusé", e)
            }
        }
    }

    /**
     * L'interface va disparaître avec sa texture : la caméra cesse d'y dessiner, puis la
     * session est refaite sans elle. Bloque (brièvement) jusqu'à ce que ce soit sans danger.
     */
    fun retirerApercu() {
        val ancien = apercu ?: return
        val fini = CountDownLatch(1)
        gestionnaire.post {
            try {
                requete?.removeTarget(ancien.surface)
                apercu = null
                refaireSession()
            } catch (e: Exception) {
                Log.w(TAG, "retrait de l'aperçu", e)
            } finally {
                ancien.liberer()
                fini.countDown()
            }
        }
        fini.await(500, TimeUnit.MILLISECONDS)
    }

    /** Crée une texture pour une nouvelle interface. Pas depuis le fil principal. */
    fun renouvelerApercu(actif: Boolean): Boolean {
        if (arrete || apercu != null) return false
        val nouveau = creerApercu(tailleApercu.width, tailleApercu.height) ?: return false
        val apercuPret = CountDownLatch(1)
        val pris = gestionnaire.post {
            if (arrete) {
                nouveau.liberer()
                return@post
            }
            apercuActif = actif
            apercu = nouveau
            try {
                refaireSession()
            } catch (e: Exception) {
                Log.w(TAG, "reprise de l'aperçu", e)
            }
            apercuPret.countDown()
        }
        if (!pris) {
            nouveau.liberer()
            return false
        }
        apercuPret.await(1, TimeUnit.SECONDS)
        return apercu === nouveau
    }

    /** Remplace la session en gardant la caméra et l'encodeur : à peine quelques images perdues. */
    private fun refaireSession() {
        val c = camera ?: return
        val s = surfaceEntree ?: return
        session = null
        apercuDansSession = false
        demarrerSession(c, s, plageIps)
    }

    /** Même forme que la vidéo envoyée, 1280 de large au plus : assez pour un écran de téléphone. */
    private fun choisirTailleApercu(tailles: Array<Size>): Size =
        tailles.filter { it.width <= 1280 && it.width * taille.height == it.height * taille.width }
            .maxByOrNull { it.width } ?: taille

    /** Débit voulu en bits par seconde (modifiable par le PC). Le débit réel baisse si le réseau ne suit pas. */
    @Volatile var debit: Int = reglages.debit
        private set

    /**
     * Change le débit de l'encodeur sans le redémarrer (demandé par le PC avec CONFIG).
     * La valeur est bornée entre [DEBIT_MIN] et [DEBIT_MAX]. Renvoie le débit appliqué.
     */
    fun changerDebit(demande: Int): Int {
        val d = demande.coerceIn(DEBIT_MIN, DEBIT_MAX)
        if (reglerEncodeur(d)) {
            debit = d
            regulateur.choisir(d)
        }
        return debit
    }

    private val regulateur = RegulateurDebit(reglages.debit)

    /** La file d'envoi déborde : le réseau ne suit pas, on allège la vidéo. */
    fun reseauSature() {
        regulateur.sature(SystemClock.elapsedRealtime())?.let {
            Log.i(TAG, "réseau saturé : débit réduit à ${it / 1000} kbit/s")
            reglerEncodeur(it)
        }
    }

    /** Une image vient de partir : si tout va bien depuis un moment, on remonte vers [debit]. */
    fun reseauFluide() {
        regulateur.fluide(SystemClock.elapsedRealtime())?.let {
            Log.i(TAG, "débit remonté à ${it / 1000} kbit/s")
            reglerEncodeur(it)
        }
    }

    private fun reglerEncodeur(d: Int): Boolean {
        try {
            encodeur?.setParameters(Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, d)
            })
            return true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "changement de débit impossible", e)
            return false
        }
    }

    private fun lireCapacites(cc: CameraCharacteristics) {
        caracteristiques = cc
        zoomMax = if (Build.VERSION.SDK_INT >= 30) {
            cc.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper ?: 1f
        } else {
            cc.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        }
        lampeDisponible = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        expositionPlage = cc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
        expositionPas = cc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
    }

    /**
     * Applique un message CONTROL du PC. Champs reconnus, tous facultatifs :
     * `zoom` (1.0 à zoom_max), `lampe` (booléen), `exposition` (index entre
     * exposition_min et exposition_max, en pas de exposition_pas EV) et
     * `mise_au_point` ("continue" ou "fixe" : garde la mise au point actuelle).
     */
    fun controler(o: JSONObject, apres: () -> Unit = {}) {
        gestionnaire.post {
            if (o.has("zoom")) zoom = o.optDouble("zoom", 1.0).toFloat().coerceIn(1f, zoomMax)
            if (o.has("lampe")) lampe = o.optBoolean("lampe") && lampeDisponible
            if (o.has("exposition")) {
                exposition = o.optInt("exposition").coerceIn(expositionPlage.lower, expositionPlage.upper)
            }
            if (o.has("mise_au_point")) focusContinu = o.optString("mise_au_point") != "fixe"
            try {
                appliquerControles()
            } catch (e: Exception) {
                Log.w(TAG, "contrôle refusé", e)
            }
            apres()
        }
    }

    /** Valeurs actuelles et possibilités des contrôles, pour HELLO et STATUS. */
    fun controles(): JSONObject = JSONObject().apply {
        put("zoom", zoom.toDouble())
        put("zoom_max", zoomMax.toDouble())
        put("lampe", lampe)
        put("lampe_disponible", lampeDisponible)
        put("exposition", exposition)
        put("exposition_min", expositionPlage.lower)
        put("exposition_max", expositionPlage.upper)
        put("exposition_pas", expositionPas.toDouble())
        put("mise_au_point", if (focusContinu) "continue" else "fixe")
    }

    /** Reconstruit la requête répétée avec les contrôles. Sur le fil de la caméra. */
    private fun appliquerControles() {
        val r = requete ?: return
        val s = session ?: return
        apercu?.takeIf { apercuDansSession }?.let {
            if (apercuActif) r.addTarget(it.surface) else r.removeTarget(it.surface)
        }
        r.set(CaptureRequest.CONTROL_AF_MODE,
            if (focusContinu) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            else CaptureRequest.CONTROL_AF_MODE_AUTO) // AUTO sans déclenchement : l'objectif ne bouge plus.
        r.set(CaptureRequest.FLASH_MODE,
            if (lampe) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        r.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposition)
        if (Build.VERSION.SDK_INT >= 30) {
            r.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        } else {
            val actif = caracteristiques?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            if (actif != null) {
                val l = (actif.width() / zoom).toInt()
                val h = (actif.height() / zoom).toInt()
                val x = (actif.width() - l) / 2
                val y = (actif.height() - h) / 2
                r.set(CaptureRequest.SCALER_CROP_REGION, Rect(x, y, x + l, y + h))
            }
        }
        s.setRepeatingRequest(r.build(), null, gestionnaire)
    }

    fun demanderImageCle() {
        try {
            encodeur?.setParameters(Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            })
        } catch (e: IllegalStateException) {
            Log.w(TAG, "demande d'image clé impossible", e)
        }
    }

    fun arreter() {
        arrete = true
        try { session?.close() } catch (_: Exception) {}
        try { camera?.close() } catch (_: Exception) {}
        try { encodeur?.stop() } catch (_: Exception) {}
        try { encodeur?.release() } catch (_: Exception) {}
        surfaceEntree?.release()
        apercu?.liberer(); apercu = null
        session = null; camera = null; encodeur = null; surfaceEntree = null; requete = null
        fil.quitSafely()
    }

    private fun choisirCamera(gc: CameraManager): String {
        val face = if (reglages.camera == "avant") CameraCharacteristics.LENS_FACING_FRONT
        else CameraCharacteristics.LENS_FACING_BACK
        val ids = gc.cameraIdList
        val id = ids.firstOrNull {
            gc.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == face
        } ?: ids.firstOrNull() ?: throw IllegalStateException("aucune caméra disponible")
        nomCamera = if (gc.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
            CameraCharacteristics.LENS_FACING_FRONT) "avant" else "arriere"
        return id
    }

    /**
     * Taille identique à la demande si possible, sinon la plus proche de même format
     * qui ne la dépasse pas. Les dimensions doivent être paires pour l'encodeur.
     */
    private fun choisirTaille(tailles: Array<Size>): Size {
        val demandee = Size(reglages.largeur, reglages.hauteur)
        if (tailles.isEmpty()) return demandee
        tailles.firstOrNull { it == demandee }?.let { return it }
        val ratio = reglages.largeur.toDouble() / reglages.hauteur
        val aireMax = reglages.largeur * reglages.hauteur
        val candidates = tailles.filter { it.width % 2 == 0 && it.height % 2 == 0 }
        return candidates
            .filter { it.width * it.height <= aireMax }
            .sortedWith(compareBy<Size> { abs(it.width.toDouble() / it.height - ratio) > 0.01 }
                .thenByDescending { it.width * it.height })
            .firstOrNull()
            ?: candidates.minByOrNull { it.width * it.height }
            ?: demandee
    }

    /** Plage d'images par seconde : fixe [ips, ips] de préférence, pour un rythme régulier. */
    private fun choisirPlageIps(plages: Array<Range<Int>>?): Range<Int>? {
        if (plages.isNullOrEmpty()) return null
        val ips = reglages.ips
        return plages.firstOrNull { it.lower == ips && it.upper == ips }
            ?: plages.filter { it.upper == ips }.maxByOrNull { it.lower }
            ?: plages.minByOrNull { abs(it.upper - ips) }
    }

    private fun creerEncodeur(): MediaCodec {
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        // Débit constant si l'encodeur le permet : évite les pointes qui saturent le Wi-Fi.
        val cbr = try {
            enc.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).encoderCapabilities
                .isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        } catch (_: Exception) { false }
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, taille.width, taille.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, reglages.debit)
            setInteger(MediaFormat.KEY_FRAME_RATE, reglages.ips)
            if (cbr) setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            // Une image clé toutes les 2 s : ce sont les plus grosses, elles provoquent des
            // à-coups en Wi-Fi. Le PC en demande une de toute façon après une perte.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            // Priorité temps réel et faible latence.
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setInteger(MediaFormat.KEY_LATENCY, 1)
            }
            // Si la caméra ne fournit plus d'images (scène fixe), on répète la dernière
            // pour que le PC continue de recevoir un flux régulier.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / reglages.ips * 3)
        }
        enc.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                // Entrée par Surface : rien à faire.
            }

            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                if (arrete) return
                try {
                    val tampon = codec.getOutputBuffer(index)
                    if (tampon != null && info.size > 0) {
                        tampon.position(info.offset)
                        tampon.limit(info.offset + info.size)
                        val donnees = ByteArray(info.size)
                        tampon.get(donnees)
                        traiterSortie(donnees, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                } catch (e: IllegalStateException) {
                    // Encodeur arrêté pendant le traitement : on ignore.
                }
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                surErreur("erreur de l'encodeur : ${e.diagnosticInfo}")
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                Log.i(TAG, "format de sortie : $format")
            }
        }, gestionnaire)
        enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        return enc
    }

    private fun traiterSortie(donnees: ByteArray, info: MediaCodec.BufferInfo) {
        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
            configCodec = donnees
            surImage(donnees, Protocole.DRAPEAU_CONFIG, info.presentationTimeUs)
            return
        }
        if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) {
            val config = configCodec
            val complet = if (config != null) config + donnees else donnees
            surImage(complet, Protocole.DRAPEAU_CLE, info.presentationTimeUs)
        } else {
            surImage(donnees, 0, info.presentationTimeUs)
        }
    }

    @Suppress("DEPRECATION") // createCaptureSession(List<Surface>) reste la voie la plus simple et marche dès l'API 21.
    private fun demarrerSession(c: CameraDevice, surface: Surface, plageIps: Range<Int>?, avecApercu: Boolean = true) {
        val surfaceApercu = if (avecApercu) apercu?.surface else null
        c.createCaptureSession(listOfNotNull(surface, surfaceApercu), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (arrete) return
                session = s
                apercuDansSession = surfaceApercu != null
                requete = c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                    addTarget(surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    if (plageIps != null) set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, plageIps)
                }
                try {
                    appliquerControles()
                } catch (e: Exception) {
                    surErreur("démarrage de la capture impossible : ${e.message}")
                }
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                if (arrete) return
                if (surfaceApercu != null) {
                    // Caméra trop limitée pour deux sorties : la vidéo du PC passe avant l'aperçu.
                    Log.w(TAG, "aperçu refusé par la caméra, diffusion sans aperçu")
                    demarrerSession(c, surface, plageIps, avecApercu = false)
                    return
                }
                surErreur("configuration de la caméra refusée pour ${taille.width}x${taille.height}")
            }
        }, gestionnaire)
    }

    companion object {
        private const val TAG = "PhoneToWebcam"
        /** Bornes du débit accepté depuis le PC (bits par seconde). */
        const val DEBIT_MIN = 250_000
        const val DEBIT_MAX = 20_000_000
    }
}
