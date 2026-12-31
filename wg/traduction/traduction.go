// Package traduction donne au tun une adresse et un DNS fixes, quel que soit
// le fournisseur : ils sont remplacés par les siens à l'entrée de wireguard-go,
// et remis à la sortie, comme le fait une box.
//
// Android remplace mal un tun : il coupe l'ancien avant que le nouveau serve,
// et le trafic sort en clair 10 à 20 ms.  Avec une adresse fixe, le même tun
// sert à tous les serveurs : il n'est jamais remplacé.
package traduction

import (
	"encoding/binary"
	"fmt"
	"math/bits"
	"net/netip"
	"sync"
	"sync/atomic"

	"golang.zx2c4.com/wireguard/tun"
)

const (
	icmp = 1
	tcp  = 6
	udp  = 17

	fin, syn, rst, ack = 1, 2, 4, 16
)

// table : un bit par port (ou identifiant d'écho).
type table [65536 / 32]atomic.Uint32

func (t *table) met(p uint16, oui bool) {
	if b := uint32(1) << (p % 32); t[p/32].Load()&b != 0 != oui {
		if oui {
			t[p/32].Or(b)
		} else {
			t[p/32].And(^b)
		}
	}
}
func (t *table) a(p uint16) bool { return t[p/32].Load()&(1<<(p%32)) != 0 }

// Tun est le tun d'Android, vu avec l'adresse et le DNS du fournisseur.
type Tun struct {
	tun.Device
	ici, dnsIci uint32 // ce que voient les applications
	la, dnsLa   uint32 // ce que veut le fournisseur
	mtu         int    // celui du tunnel ; le tun peut en avoir un plus grand
	// Flux dont l'application a visé le DNS fixe : seules leurs réponses sont
	// traduites, car 9.9.9.9 ou 1.1.1.1 peuvent aussi être visés pour eux-mêmes.
	dnsTCP, dnsUDP, dnsICMP table
	// De même pour les paquets reçus en fragments, par identifiant : seul le
	// premier porte un port.
	dnsFragments table
	// Connexions ouvertes depuis que ce tunnel est monté.
	ouvertes, quic table

	verrou sync.Mutex // sorties
	gardes [][]byte
}

// Nouveau : « adresse DNS » du tun, « adresse DNS MTU » du fournisseur.
func Nouveau(t tun.Device, regles string) (*Tun, error) {
	var ici, dnsIci, la, dnsLa string
	r := &Tun{Device: t}
	if _, err := fmt.Sscan(regles, &ici, &dnsIci, &la, &dnsLa, &r.mtu); err != nil {
		return nil, fmt.Errorf("règles de traduction : %w", err)
	}
	for _, x := range []struct {
		texte string
		ou    *uint32
	}{{ici, &r.ici}, {dnsIci, &r.dnsIci}, {la, &r.la}, {dnsLa, &r.dnsLa}} {
		a, err := netip.ParseAddr(x.texte)
		if err != nil || !a.Is4() {
			return nil, fmt.Errorf("adresse de traduction refusée")
		}
		o := a.As4()
		*x.ou = binary.BigEndian.Uint32(o[:])
	}
	if r.mtu < 576 || r.mtu > 65535 {
		return nil, fmt.Errorf("MTU refusé")
	}
	return r, nil
}

func (t *Tun) MTU() (int, error) { return t.mtu, nil }

// Read : ce que les applications envoient.  Un paquet écarté a une taille
// nulle, que wireguard-go saute.
func (t *Tun) Read(bufs [][]byte, tailles []int, debut int) (int, error) {
	n, err := t.Device.Read(bufs, tailles, debut)
	for i := range n {
		p := bufs[i][debut : debut+tailles[i]]
		if passe, reponse := t.sortant(p); !passe {
			tailles[i] = 0
			if reponse != nil {
				// Une réponse perdue sera redemandée : rien à faire d'une erreur.
				_, _ = t.Device.Write([][]byte{append(make([]byte, debut), reponse...)}, debut)
			}
		}
	}
	return n, err
}

// Write : ce qui arrive du tunnel.
func (t *Tun) Write(bufs [][]byte, debut int) (int, error) {
	t.verrou.Lock()
	defer t.verrou.Unlock()
	t.gardes = t.gardes[:0]
	for _, b := range bufs {
		if t.entrant(b[debut:]) {
			t.gardes = append(t.gardes, b)
		}
	}
	if len(t.gardes) == 0 {
		return 0, nil
	}
	return t.Device.Write(t.gardes, debut)
}

var gros = binary.BigEndian

// entete : longueur de l'en-tête IPv4, et si l'en-tête suivant est présent
// (absent des fragments, sauf du premier).  0 : paquet refusé.
func entete(p []byte) (h int, premier bool) {
	if len(p) < 20 || p[0]>>4 != 4 {
		return 0, false
	}
	h = int(p[0]&15) * 4
	if n := int(gros.Uint16(p[2:])); h < 20 || n < h || n > len(p) {
		return 0, false
	}
	return h, gros.Uint16(p[6:])&0x1fff == 0
}

func (t *Tun) sortant(p []byte) (passe bool, reponse []byte) {
	h, premier := entete(p)
	// Une autre adresse que la nôtre (celle du Wi-Fi) n'a rien à faire chez le
	// fournisseur, qui la refuserait.
	if h == 0 || gros.Uint32(p[12:]) != t.ici {
		return false, nil
	}
	s := p[h:gros.Uint16(p[2:])]
	if len(s)+h > t.mtu {
		return false, refus(p, h, 4, t.mtu) // le noyau découpera lui-même la suite
	}
	dest := gros.Uint32(p[16:])
	if premier {
		switch p[9] {
		case tcp:
			if len(s) < 20 {
				return false, nil
			}
			port := gros.Uint16(s)
			if s[13]&syn != 0 {
				t.ouvertes.met(port, true)
				t.borner(s)
			} else if !t.ouvertes.a(port) {
				// Ouverte avant ce tunnel, donc sous une autre adresse : elle est
				// perdue.  Le dire tout de suite, sans montrer au site deux
				// adresses pour un même visiteur.
				return false, coupure(p, h)
			}
			t.dnsTCP.met(port, dest == t.dnsIci)
		case udp:
			if len(s) < 8 {
				return false, nil
			}
			port := gros.Uint16(s)
			// QUIC, comme TCP : les paquets courts (01……) suivent toujours une
			// ouverture.  Tout autre premier octet n'est pas une suite de QUIC.
			if gros.Uint16(s[2:]) == 443 && len(s) > 8 {
				if s[8]&0xc0 != 0x40 {
					t.quic.met(port, true)
				} else if !t.quic.a(port) {
					return false, refus(p, h, 3, 0)
				}
			}
			t.dnsUDP.met(port, dest == t.dnsIci)
		case icmp:
			if len(s) < 8 {
				return false, nil
			}
			if s[0] == 8 {
				t.dnsICMP.met(gros.Uint16(s[4:]), dest == t.dnsIci)
			} else if d, ok := cite(s); ok {
				// Notre refus d'un paquet reçu, qu'il cite.
				if gros.Uint32(d[16:]) == t.ici {
					changer(d, 0, 16, t.la)
				}
				if gros.Uint32(d[12:]) == t.dnsIci {
					changer(d, 0, 12, t.dnsLa)
				}
			}
		}
	}
	h4 := h
	if !premier {
		h4 = 0
	}
	changer(p, h4, 12, t.la)
	if dest == t.dnsIci {
		changer(p, h4, 16, t.dnsLa)
	}
	return true, nil
}

func (t *Tun) entrant(p []byte) bool {
	h, premier := entete(p)
	if h == 0 || gros.Uint32(p[16:]) != t.la {
		return false
	}
	s := p[h:gros.Uint16(p[2:])]
	dns := false
	if premier {
		switch p[9] {
		case tcp:
			if len(s) < 20 {
				return false
			}
			dns = t.dnsTCP.a(gros.Uint16(s[2:]))
			if s[13]&syn != 0 {
				t.borner(s)
			}
		case udp:
			if len(s) < 8 {
				return false
			}
			dns = t.dnsUDP.a(gros.Uint16(s[2:]))
		case icmp:
			if len(s) < 8 {
				return false
			}
			if s[0] == 0 {
				dns = t.dnsICMP.a(gros.Uint16(s[4:]))
			} else if d, ok := cite(s); ok && gros.Uint32(d[12:]) == t.la {
				hd := int(d[0]&15) * 4
				if gros.Uint32(d[16:]) == t.dnsLa && len(d) >= hd+8 && t.versDNS(d[9], d[hd:]) {
					changer(d, 0, 16, t.dnsIci)
					dns = true
				}
				changer(d, 0, 12, t.ici)
			}
		}
	}
	h4 := h
	if !premier {
		h4 = 0
		dns = t.dnsFragments.a(gros.Uint16(p[4:]))
	} else if p[6]&0x20 != 0 { // d'autres suivent
		t.dnsFragments.met(gros.Uint16(p[4:]), dns)
	}
	changer(p, h4, 16, t.ici)
	if dns && gros.Uint32(p[12:]) == t.dnsLa {
		changer(p, h4, 12, t.dnsIci)
	}
	return true
}

func (t *Tun) versDNS(proto byte, s []byte) bool {
	switch proto {
	case tcp:
		return t.dnsTCP.a(gros.Uint16(s))
	case udp:
		return t.dnsUDP.a(gros.Uint16(s))
	case icmp:
		return t.dnsICMP.a(gros.Uint16(s[4:]))
	}
	return false
}

// cite : le paquet que rapporte une erreur ICMP.
func cite(s []byte) ([]byte, bool) {
	switch s[0] {
	case 3, 4, 5, 11, 12:
		if len(s) >= 28 && s[8]>>4 == 4 && int(s[8]&15)*4 >= 20 && len(s) >= 8+int(s[8]&15)*4 {
			return s[8:], true
		}
	}
	return nil, false
}

// somme corrige une somme de contrôle quand un mot de 16 bits change (RFC 1624).
func somme(c, avant, apres uint16) uint16 {
	x := uint32(^c) + uint32(^avant) + uint32(apres)
	x = x&0xffff + x>>16
	x = x&0xffff + x>>16
	return ^uint16(x)
}

// changer remplace l'adresse placée en `ou` et corrige les sommes : celle de
// l'en-tête IP, et si h != 0 celle de TCP ou UDP, qui couvre les adresses.
// Dans un paquet cité (h = 0), la somme de l'en-tête compense l'adresse : celle
// de l'ICMP qui le porte reste juste.
func changer(p []byte, h, ou int, a uint32) {
	v := gros.Uint32(p[ou:])
	gros.PutUint32(p[ou:], a)
	corrige := func(c uint16) uint16 {
		return somme(somme(c, uint16(v>>16), uint16(a>>16)), uint16(v), uint16(a))
	}
	gros.PutUint16(p[10:], corrige(gros.Uint16(p[10:])))
	if h == 0 {
		return
	}
	switch p[9] {
	case tcp:
		gros.PutUint16(p[h+16:], corrige(gros.Uint16(p[h+16:])))
	case udp:
		if c := gros.Uint16(p[h+6:]); c != 0 { // 0 : sans somme
			if c = corrige(c); c == 0 {
				c = 0xffff
			}
			gros.PutUint16(p[h+6:], c)
		}
	}
}

// borner : à l'ouverture d'une connexion, chaque bout annonce la taille de ses
// segments d'après son MTU ; celui du tun peut dépasser celui du tunnel.
func (t *Tun) borner(s []byte) {
	fin := min(int(s[12]>>4)*4, len(s))
	for i := 20; i+1 < fin; {
		switch s[i] {
		case 0:
			return
		case 1:
			i++
			continue
		}
		n := int(s[i+1])
		if n < 2 || i+n > fin {
			return
		}
		if s[i] == 2 && n == 4 {
			avant, apres := gros.Uint16(s[i+2:]), uint16(t.mtu-40)
			if avant > apres {
				gros.PutUint16(s[i+2:], apres)
				if i%2 != 0 { // à cheval sur deux mots
					avant, apres = bits.ReverseBytes16(avant), bits.ReverseBytes16(apres)
				}
				gros.PutUint16(s[16:], somme(gros.Uint16(s[16:]), avant, apres))
			}
			return
		}
		i += n
	}
}

func total(p []byte, s uint32) uint16 {
	for i := 0; i+1 < len(p); i += 2 {
		s += uint32(gros.Uint16(p[i:]))
	}
	if len(p)%2 != 0 {
		s += uint32(p[len(p)-1]) << 8
	}
	for s > 0xffff {
		s = s&0xffff + s>>16
	}
	return ^uint16(s)
}

// reponse : un paquet IPv4 du destinataire de `p` à son auteur.
func reponse(p []byte, proto byte, n int) []byte {
	r := make([]byte, 20+n)
	r[0], r[8], r[9] = 0x45, 64, proto
	gros.PutUint16(r[2:], uint16(len(r)))
	copy(r[12:16], p[16:20])
	copy(r[16:20], p[12:16])
	gros.PutUint16(r[10:], total(r[:20], 0))
	return r
}

// refus : « destination injoignable », code 3 (port fermé) ou 4 (trop grand,
// avec la taille qui passe).
func refus(p []byte, h int, code byte, mtu int) []byte {
	if p[9] == icmp && len(p) > h && p[h] != 8 && p[h] != 0 {
		return nil // jamais d'erreur au sujet d'une erreur
	}
	n := min(h+8, len(p))
	r := reponse(p, icmp, 8+n)
	m := r[20:]
	m[0], m[1] = 3, code
	gros.PutUint16(m[6:], uint16(mtu))
	copy(m[8:], p[:n])
	gros.PutUint16(m[2:], total(m, 0))
	return r
}

// coupure : RST, à la place du serveur.
func coupure(p []byte, h int) []byte {
	s := p[h:]
	if s[13]&rst != 0 || s[13]&ack == 0 {
		return nil
	}
	r := reponse(p, tcp, 20)
	m := r[20:]
	copy(m[0:2], s[2:4])
	copy(m[2:4], s[0:2])
	copy(m[4:8], s[8:12]) // ce que l'application attend ensuite
	m[12], m[13] = 5<<4, rst
	pseudo := uint32(tcp) + 20
	for i := 12; i < 20; i += 2 {
		pseudo += uint32(gros.Uint16(r[i:]))
	}
	gros.PutUint16(m[16:], total(m, pseudo))
	return r
}
