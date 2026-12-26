package org.katakomba.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ConfWgTest {
    // Clés fictives : octets répétés.
    private fun cle(o: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { o.toByte() })

    private fun conf(
        interfaceEnPlus: String = "", endpoint: String = "185.107.56.211:51820",
        adresse: String = "10.2.0.2/32", dns: String = "10.2.0.1", tete: String = "",
    ) = "$tete\n[Interface]\nPrivateKey = ${cle(1)}\nAddress = $adresse\nDNS = $dns\n" +
        "$interfaceEnPlus\n[Peer]\nPublicKey = ${cle(2)}\nAllowedIPs = 0.0.0.0/0, ::/0\n" +
        "Endpoint = $endpoint\n"

    private fun refus(texte: String): String =
        try { ConfWg.lire(texte); "" } catch (e: ConfRefusee) { e.motifs.joinToString("|") { "${it.quoi} ${it.precision}" } }

    @Test fun proton() {
        val c = ConfWg.lire(conf().replace("\n", "\r\n"))   // Proton écrit en CRLF
        assertEquals("proton", c.emballage)
        assertEquals("185.107.56.211:443", c.serveur)       // Stealth : TCP 443
        assertEquals("10.2.0.2", c.adresse)
        assertEquals(listOf("10.2.0.1"), c.dns)
        assertEquals(1320, c.mtu)
        assertEquals(
            listOf("--emballage", "proton", "--serveur", "185.107.56.211:443"), c.optionsPont())
    }

    @Test fun mullvadReconnuParDnsOuIpv6() {
        assertEquals("mullvad", ConfWg.lire(conf(dns = "10.64.0.1")).emballage)
        val c = ConfWg.lire(
            conf(adresse = "10.66.1.2/32,fc00:bbbb:bbbb:bb01::3:102/128", dns = "9.9.9.9"))
        assertEquals("mullvad", c.emballage)
        assertEquals("10.66.1.2", c.adresse)
        assertEquals("proton",
            ConfWg.lire(conf(adresse = "10.2.0.2/32,fc00:bbbb:bbbb:bb02::1/128")).emballage)
    }

    @Test fun ivpnParCommentaires() {
        val tete = "# Katakomba-Emballage = ivpn\n# Katakomba-Serveur = 95.211.198.169:80\n" +
            "# Katakomba-Cible = 95.211.198.167:15351\n" +
            "# Katakomba-UUID = 27de860d-5601-412d-8b71-baa048a94b98"
        val c = ConfWg.lire(conf(tete = tete))
        assertEquals("95.211.198.169:80", c.serveur)
        assertTrue(c.optionsPont().containsAll(listOf("--cible", "95.211.198.167:15351", "--uuid")))
        assertTrue("IVPN Katakomba-Serveur" in refus(conf(tete = "# Katakomba-Emballage = ivpn")))
    }

    @Test fun unNomNEstJamaisAccepte() {
        for (e in listOf("nl.exemple.net:51820", "1.2.3:1", "1.2.3.400:1", "1.2.3.4", "1.2.3.4:0",
                "1.2.3.4:70000", "2001:db8::1:443", "[1.2.3.4]:443", "court.onion:443")) {
            assertTrue(e, "ENDPOINT" in refus(conf(endpoint = e)))
        }
        assertEquals("[2001:db8::1]:443", ConfWg.lire(conf(endpoint = "[2001:db8::1]:51820")).serveur)
        assertNull(ConfWg.ip("localhost"))
        assertNull(ConfWg.ip("a:b.exemple"))
    }

    @Test fun onionSeulementEnUdpSurTcp() {
        val o = "a".repeat(56) + ".onion:443"
        assertEquals(o, ConfWg.lire(conf(endpoint = o, dns = "10.64.0.1")).serveur)
        assertTrue("ONION" in refus(conf(endpoint = o)))
    }

    @Test fun refus() {
        assertTrue("CLE PrivateKey" in refus(conf().replace(cle(1), "court")))
        assertTrue("ABSENT PublicKey" in refus(conf().replace("PublicKey", "Autre")))
        assertTrue("UN_PAIR" in refus(conf() + "[Peer]\nPublicKey = ${cle(3)}\n"))
        assertTrue("SANS_IPV4" in refus(conf(adresse = "2001:db8::2/128")))
        assertTrue("SECTION" in refus("[Autre]\n" + conf()))
        assertTrue("VOLUMINEUX" in refus("#".repeat(ConfWg.TAILLE_MAX + 1)))
        assertTrue(refus("").isNotEmpty())
    }

    @Test fun scriptsIgnoresEtMtuBorne() {
        val c = ConfWg.lire(conf(interfaceEnPlus = "PostUp = rm -rf /\nMTU = 9000"))
        assertEquals(1320, c.mtu)
        assertEquals(1380, ConfWg.lire(conf(interfaceEnPlus = "MTU = 1380")).mtu)
        assertFalse("rm" in c.reglagesWg(1, 2))
    }

    @Test fun reglagesDeWireguardGo() {
        val r = ConfWg.lire(conf()).reglagesWg(51871, 51873).lines()
        assertEquals("private_key=" + "01".repeat(32), r[0])
        assertTrue(r.indexOf("public_key=" + "02".repeat(32)) < r.indexOf("endpoint=127.0.0.1:51871"))
        assertTrue("listen_port=51873" in r)
    }

    @Test fun lesClesNePassentPasDansLeTexte() {
        assertFalse(cle(1) in ConfWg.lire(conf()).toString())
    }

    /** WireGuard accepte plusieurs lignes Address et DNS. */
    @Test fun lignesRepetees() {
        val c = ConfWg.lire(conf(interfaceEnPlus = "Address = fc00:bbbb:bbbb:bb01::3:102/128\nDNS = 10.2.0.9"))
        assertEquals("10.2.0.2", c.adresse)
        assertEquals("mullvad", c.emballage)
        assertEquals(listOf("10.2.0.1", "10.2.0.9"), c.dns)
        // Une clé répétée, elle, ne se concatène pas.
        assertEquals(cle(4), ConfWg.lire(conf(interfaceEnPlus = "PrivateKey = ${cle(4)}")).clePrivee)
    }

    /** Fichiers abîmés ou hostiles : un refus, jamais une autre exception. */
    @Test fun texteQuelconque() {
        val alea = kotlin.random.Random(7)
        val base = conf()
        val signes = "[]=#:/.,\n\r \u0000\uFEFF9aZ+-é"
        repeat(20_000) {
            val t = StringBuilder(base)
            repeat(alea.nextInt(1, 12)) {
                val i = alea.nextInt(t.length)
                when (alea.nextInt(3)) {
                    0 -> t.deleteCharAt(i)
                    1 -> t.insert(i, signes[alea.nextInt(signes.length)])
                    else -> t.setCharAt(i, signes[alea.nextInt(signes.length)])
                }
            }
            try {
                val c = ConfWg.lire(t.toString())
                // Accepté : rien ne peut ajouter une ligne aux réglages.
                assertEquals(7, c.reglagesWg(1, 2).trimEnd().lines().size)
                Circuit.demande(c.serveur)
            } catch (_: ConfRefusee) {}
        }
    }

    /** Rouvrir le tun laisse passer des paquets : seulement s'il le faut. */
    @Test fun memeTunEntreServeursDUnCompte() {
        val c = ConfWg.lire(conf())
        assertEquals(c.forme, ConfWg.lire(conf(endpoint = "146.70.1.2:51820")).forme)
        assertNotEquals(c.forme, ConfWg.lire(conf(adresse = "10.2.0.3/32")).forme)
        assertNotEquals(c.forme, ConfWg.lire(conf(dns = "10.2.0.9")).forme)
        assertNotEquals(c.forme, ConfWg.lire(conf(interfaceEnPlus = "MTU = 1380")).forme)
    }
}
