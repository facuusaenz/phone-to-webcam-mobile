package com.phonetowebcam.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log

/** Annonce le téléphone sur le Wi-Fi (mDNS / Bonjour) pour que le PC le trouve sans saisir d'IP. */
class AnnonceMdns(contexte: Context) {
    private val nsd = contexte.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var ecouteur: NsdManager.RegistrationListener? = null

    fun annoncer(port: Int) {
        retirer()
        val nom = "${Build.MANUFACTURER} ${Build.MODEL}"
        val info = NsdServiceInfo().apply {
            serviceName = "Phone to Webcam $nom"
            serviceType = Protocole.SERVICE_MDNS
            setPort(port)
            setAttribute("nom", nom)
            setAttribute("proto", Protocole.VERSION.toString())
        }
        val e = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Log.i(TAG, "annoncé : ${i.serviceName}") }
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) { Log.w(TAG, "annonce mDNS refusée ($code)") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        ecouteur = e
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, e)
    }

    fun retirer() {
        ecouteur?.let { try { nsd.unregisterService(it) } catch (_: IllegalArgumentException) {} }
        ecouteur = null
    }

    companion object { private const val TAG = "PhoneToWebcam" }
}
