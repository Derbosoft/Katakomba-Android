package org.katakomba.android

import com.google.zxing.BarcodeFormat
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

class PiecesTest {
    private val cle = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
    private val texte = "[Interface]\nPrivateKey = $cle\nAddress = 10.2.0.2/32\nDNS = 10.2.0.1\n\n" +
        "[Peer]\n# NL-FREE#12\nPublicKey = $cle\nAllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = 185.107.56.211:51820\n"

    // ── Noms ──
    @Test fun paysDuNom() {
        assertEquals("NL", Noms.pays("nl-ams-wg-001"))
        assertEquals("CH", Noms.pays("wg-CH-12"))
        assertEquals("NL", Noms.pays("NL-FREE#12"))
        assertEquals("GB", Noms.pays("uk-lon-wg-302"))
        assertNull(Noms.pays("Maison"))
        assertNull(Noms.pays("serveur de la maison"))
        assertEquals("CH", Noms.pays("mon serveur CH"))
        assertNull(Noms.pays("wg-zz-1"))
        assertEquals("\uD83C\uDDEB\uD83C\uDDF7", Noms.drapeau("fr"))
    }

    @Test fun nomPropose() {
        val conf = ConfWg.lire(texte)
        assertEquals("NL-FREE#12", Noms.proposer(conf, texte, "wg0.conf"))
        val sans = texte.replace("# NL-FREE#12\n", "")
        assertEquals("se-got-wg-001", Noms.proposer(conf, sans, "se-got-wg-001.conf"))
        assertEquals("Proton", Noms.proposer(conf, sans, null))
        assertEquals(40, Noms.proposer(conf, sans, "x".repeat(300)).length)
        assertEquals("ab", Noms.nettoyer(" a\nb\u0000 "))
    }

    // ── Tor seul ──
    @Test fun torSeulJamaisSansLeVouloir() {
        val a = Serveur("a", "a", texte)
        assertNull(Serveurs.choix(emptyList(), null))
        // Serveur disparu : un autre, ou rien.
        assertNull(Serveurs.choix(emptyList(), "a"))
        assertEquals("a", Serveurs.choix(listOf(a), "disparu")!!.id)
        assertTrue(Serveurs.choix(emptyList(), Serveurs.TOR)!!.torSeul)
        assertTrue(Serveurs.choix(listOf(a), Serveurs.TOR)!!.torSeul)
        assertTrue(!a.torSeul && a.forme != Serveurs.torSeul.forme)
        assertNull(Serveurs.torSeul.pays)
    }

    // ── Routes ──
    @Test fun routesHorsLocal() {
        val routes = Routes.horsLocal()
        fun couverte(ip: String) = routes.count { (r, p) ->
            Routes.entier(ip) shr (32 - p) == Routes.entier(r) shr (32 - p)
        }
        for (ip in listOf("10.0.0.0", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.3.4")) {
            assertEquals(ip, 0, couverte(ip))
        }
        for (ip in listOf("0.0.0.0", "9.255.255.255", "11.0.0.0", "172.15.255.255", "172.32.0.0", "192.167.255.255",
                "192.169.0.0", "169.253.255.255", "169.255.0.0", "255.255.255.255", "1.1.1.1")) {
            assertEquals(ip, 1, couverte(ip))
        }
        // Rien d'oublié, rien en double : routes + locaux = tout l'IPv4.
        val total = (routes + Routes.LOCAUX).sumOf { (_, p) -> 1L shl (32 - p) }
        assertEquals(1L shl 32, total)
    }

    // ── QR code ──
    private fun image(contenu: String, negatif: Boolean): RGBLuminanceSource {
        val m = QRCodeWriter().encode(contenu, BarcodeFormat.QR_CODE, 600, 600)
        return RGBLuminanceSource(600, 600, IntArray(360_000) {
            if (m.get(it % 600, it / 600) != negatif) 0xFF000000.toInt() else -1
        })
    }

    @Test fun qrDUnConf() {
        assertEquals(texte, Qr.lire(image(texte, false)))
        assertEquals(texte, Qr.lire(image(texte, true)))       // site en thème sombre
        assertEquals("proton", ConfWg.lire(Qr.lire(image(texte, false))!!).emballage)
    }

    @Test fun qrAbsent() {
        val alea = Random(1)
        assertNull(Qr.lire(RGBLuminanceSource(300, 300, IntArray(90_000) { alea.nextInt() })))
        assertNull(Qr.lire(RGBLuminanceSource(300, 300, IntArray(90_000))))
    }

    // ── SOCKS de la mesure : mêmes octets que le pont (flux.rs) ──
    @Test fun demandeSocks() {
        val ip = byteArrayOf(5, 1, 0, 1, 0xb9.toByte(), 0x6b, 0x38, 0xd3.toByte(), 1, 0xbb.toByte())
        assertArrayEquals(ip, Circuit.demande("185.107.56.211:443"))
        val onion = "a".repeat(56) + ".onion"
        assertArrayEquals(
            byteArrayOf(5, 1, 0, 3, 62) + onion.toByteArray() + byteArrayOf(0, 80), Circuit.demande("$onion:80"))
        assertEquals(4, Circuit.demande("[2001:db8::1]:443")[3].toInt())
    }

    // ── Âge de la poignée de main ──
    @Test fun silenceDuServeur() {
        val s = Silence()
        assertTrue(!s.dure(false, 5_000))
        assertTrue(!s.dure(false, 5_000 + Silence.ANORMAL - 1))
        assertTrue(s.dure(false, 5_000 + Silence.ANORMAL))
        assertTrue(!s.dure(true, 40_000))              // il répond : on repart de zéro
        assertTrue(!s.dure(false, 41_000))
        assertTrue(s.dure(false, 41_000 + Silence.ANORMAL))
        s.oublier()
        assertTrue(!s.dure(false, 90_000))
    }

    @Test fun poigneeSansHorlogeMurale() {
        val p = Poignee()
        assertTrue(!p.fraiche(0, 5_000) && !p.faite)                 // pas encore
        assertTrue(p.fraiche(1_800_000_000, 10_000) && p.faite)
        assertTrue(p.fraiche(1_800_000_000, 10_000 + Poignee.PERIMEE - 1))
        assertTrue(!p.fraiche(1_800_000_000, 10_000 + Poignee.PERIMEE))
        // L'horloge du téléphone recule d'un an : une nouvelle date reste une nouvelle poignée.
        assertTrue(p.fraiche(1_768_000_000, 400_000))
        assertTrue(!p.fraiche(1_768_000_000, 700_000))
        p.oublier()
        assertTrue(!p.fraiche(0, 700_001) && !p.faite)
    }

    // ── Réglages de Tor ──
    @Test fun torrc() {
        assertEquals(emptyList<String>(), Options().torrc(null))
        assertEquals(listOf("ReducedConnectionPadding 1"), Options(energie = Energie.ECO).torrc(null))
        val o = Options(paysExclus = setOf("us", "fr", "x\nSocksPort 9050"))
        assertEquals(listOf("GeoIPFile /g", "GeoIPv6File /dev/null", "ExcludeExitNodes {fr},{us}"), o.torrc("/g"))
        assertTrue(o.torrc(null).isEmpty())                     // sans base, Tor refuserait
        // Assez court pour renouveler la session avant qu'elle passe pour morte.
        assertTrue(Energie.entries.all { 120 + Options(energie = it).maintien < 200 })
    }

    /** Écarter la seule IPv4 ne suffit pas : Tor rappelle le relais en IPv6. */
    @Test fun relaisMuet() {
        val r = """
            250+ns/id/A3435BE1272602474323D13E1AB4A823F64103AE=
            r exemple o0Nb4ScmAkdDI9E+GrSoI/ZBA64 AAAAAAAAAAAAAAAAAAAAAAAAAAA 2038-01-01 00:00:00 192.0.2.7 9300 0
            a [2001:db8::7d77]:9300
            s Fast Guard Running Stable Valid
            .
            250 OK
        """.trimIndent()
        assertEquals(
            "ReachableAddresses reject 192.0.2.7:*, reject [2001:db8::7d77]:*, accept *:*",
            ProcessusTor.eviter(ProcessusTor.adresses(r)),
        )
        assertEquals(emptyList<String>(), ProcessusTor.adresses("552 Unrecognized key"))
    }
}
