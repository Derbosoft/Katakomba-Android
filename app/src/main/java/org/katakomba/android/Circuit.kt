package org.katakomba.android

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.DataInputStream
import java.io.File
import java.io.IOException

/**
 * Latence du circuit Tor : temps d'ouverture d'une connexion vers le serveur
 * VPN, par le même proxy que le pont, donc par le même circuit.  Aucun autre
 * site n'est contacté.
 */
object Circuit {
    private const val ESSAIS = 5
    private const val DELAI = 10_000

    /** Médiane en ms, ou null si la mesure n'a pas abouti. */
    fun latence(socks: File, serveur: String): Int? {
        val temps = mutableListOf<Int>()
        repeat(ESSAIS) {
            try { temps += ouvrir(socks, serveur) } catch (_: IOException) {}
        }
        return if (temps.size <= ESSAIS / 2) null else temps.sorted()[temps.size / 2]
    }

    private fun ouvrir(socks: File, serveur: String): Int = LocalSocket().use { s ->
        s.connect(LocalSocketAddress(socks.path, LocalSocketAddress.Namespace.FILESYSTEM))
        s.soTimeout = DELAI
        val entree = DataInputStream(s.inputStream)
        s.outputStream.write(byteArrayOf(5, 1, 0))
        if (entree.readUnsignedShort() != 0x0500) throw IOException("SOCKS")
        val debut = System.nanoTime()
        s.outputStream.write(demande(serveur))
        entree.readUnsignedByte()
        if (entree.readUnsignedByte() != 0) throw IOException("SOCKS")
        ((System.nanoTime() - debut) / 1_000_000).toInt()
    }

    /** CONNECT de SOCKS5 ; `serveur` vient de ConfWg : une IP ou un .onion. */
    fun demande(serveur: String): ByteArray {
        val hote = serveur.substringBeforeLast(':').removeSurrounding("[", "]")
        val port = serveur.substringAfterLast(':').toInt()
        val ip = ConfWg.ip(hote)?.address
        val adresse = when (ip?.size) {
            4 -> byteArrayOf(1) + ip
            16 -> byteArrayOf(4) + ip
            else -> byteArrayOf(3, hote.length.toByte()) + hote.toByteArray(Charsets.US_ASCII)
        }
        return byteArrayOf(5, 1, 0) + adresse + byteArrayOf((port shr 8).toByte(), port.toByte())
    }
}
