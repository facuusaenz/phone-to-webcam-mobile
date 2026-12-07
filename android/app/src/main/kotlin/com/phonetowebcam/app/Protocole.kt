package com.phonetowebcam.app

import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Protocole Phone to Webcam, version 1. Même format que le cœur Rust du PC
 * (phone-to-webcam-desktop/core/src/protocole.rs) :
 *   [type : 1 octet][longueur : u32 gros-boutiste][contenu]
 */
object Protocole {
    const val VERSION = 1
    const val PORT_PAR_DEFAUT = 47470
    const val SERVICE_MDNS = "_phonetowebcam._tcp"
    const val TAILLE_MAX = 16 * 1024 * 1024

    const val HELLO: Int = 0x01
    const val PAIR: Int = 0x02
    const val CONFIG: Int = 0x03
    const val VIDEO: Int = 0x10
    const val CONTROL: Int = 0x20
    const val STATUS: Int = 0x21
    const val KEYFRAME: Int = 0x22
    const val PING: Int = 0x30
    const val PONG: Int = 0x31
    const val AUDIO: Int = 0x40

    const val DRAPEAU_CLE = 0x01
    const val DRAPEAU_CONFIG = 0x02

    class Message(val type: Int, val contenu: ByteArray)

    @Throws(IOException::class)
    fun lire(entree: DataInputStream): Message {
        val type = entree.readUnsignedByte()
        val longueur = entree.readInt()
        if (longueur < 0 || longueur > TAILLE_MAX) throw IOException("message trop grand ($longueur)")
        val contenu = ByteArray(longueur)
        entree.readFully(contenu)
        return Message(type, contenu)
    }

    /** Écrit un message complet. L'appelant doit synchroniser l'accès au flux. */
    @Throws(IOException::class)
    fun ecrire(sortie: OutputStream, type: Int, vararg parties: ByteArray) {
        val longueur = parties.sumOf { it.size }
        val entete = byteArrayOf(
            type.toByte(),
            (longueur ushr 24).toByte(), (longueur ushr 16).toByte(),
            (longueur ushr 8).toByte(), longueur.toByte()
        )
        sortie.write(entete)
        for (p in parties) sortie.write(p)
        sortie.flush()
    }

    /** En-tête d'un message VIDEO : drapeaux (1 octet) + horodatage en µs (8 octets). */
    fun enteteVideo(drapeaux: Int, ptsUs: Long): ByteArray {
        val e = ByteArray(9)
        e[0] = drapeaux.toByte()
        for (i in 0 until 8) e[1 + i] = (ptsUs ushr (56 - 8 * i)).toByte()
        return e
    }
}
