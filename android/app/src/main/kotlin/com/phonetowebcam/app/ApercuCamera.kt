package com.phonetowebcam.app

import android.os.Handler
import android.util.Log
import android.view.Surface
import io.flutter.view.TextureRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Texture Flutter dans laquelle la caméra dessine l'aperçu. Les images vont du capteur à
 * l'écran sans passer par Dart ni par l'encodeur.
 */
class ApercuCamera private constructor(
    private val producteur: TextureRegistry.SurfaceProducer,
    private val principal: Handler,
    val largeur: Int,
    val hauteur: Int,
) {
    val id: Long = producteur.id()
    val surface: Surface = producteur.surface

    /** Vrai si Flutter redresse lui-même l'image selon le capteur (anciens Android). */
    val redressee: Boolean = producteur.handlesCropAndRotation()

    /** À appeler une fois la caméra fermée. */
    fun liberer() {
        principal.post {
            try {
                producteur.release()
            } catch (e: RuntimeException) {
                // L'interface a disparu entre-temps : le moteur Flutter a déjà détruit la texture.
                Log.i("PhoneToWebcam", "aperçu déjà libéré par Flutter")
            }
        }
    }

    companion object {
        /**
         * Crée la texture sur le fil principal, comme Flutter l'exige, et attend le résultat.
         * Null si c'est impossible : la diffusion se fait alors sans aperçu.
         * Ne pas appeler depuis le fil principal.
         */
        fun creer(textures: TextureRegistry, principal: Handler, largeur: Int, hauteur: Int): ApercuCamera? {
            var resultat: ApercuCamera? = null
            var abandonne = false
            val verrou = Any()
            val fini = CountDownLatch(1)
            principal.post {
                synchronized(verrou) {
                    if (!abandonne) {
                        try {
                            val p = textures.createSurfaceProducer(TextureRegistry.SurfaceLifecycle.manual)
                            p.setSize(largeur, hauteur)
                            resultat = ApercuCamera(p, principal, largeur, hauteur)
                        } catch (e: RuntimeException) {
                            Log.w("PhoneToWebcam", "aperçu impossible", e)
                        }
                    }
                }
                fini.countDown()
            }
            fini.await(1, TimeUnit.SECONDS)
            return synchronized(verrou) { abandonne = true; resultat }
        }
    }
}
