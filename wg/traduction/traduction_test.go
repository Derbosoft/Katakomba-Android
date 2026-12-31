package traduction

import (
	"bytes"
	"math/rand"
	"net/netip"
	"testing"
)

const ici, dnsIci, la, dnsLa, site = "10.111.222.1", "198.18.0.1", "10.2.0.2", "10.2.0.1", "93.184.216.34"

func neuf(t testing.TB, mtu string) *Tun {
	r, err := Nouveau(nil, ici+" "+dnsIci+" "+la+" "+dnsLa+" "+mtu)
	if err != nil {
		t.Fatal(err)
	}
	return r
}

func ip(proto byte, de, vers string, s []byte) []byte {
	p := make([]byte, 20, 20+len(s))
	p[0], p[8], p[9] = 0x45, 64, proto
	gros.PutUint16(p[2:], uint16(20+len(s)))
	a, b := netip.MustParseAddr(de).As4(), netip.MustParseAddr(vers).As4()
	copy(p[12:], a[:])
	copy(p[16:], b[:])
	gros.PutUint16(p[10:], total(p, 0))
	return append(p, s...)
}

func pseudo(p []byte) uint32 {
	x := uint32(p[9]) + uint32(len(p)-20)
	for i := 12; i < 20; i += 2 {
		x += uint32(gros.Uint16(p[i:]))
	}
	return x
}

func seg(de, vers string, sp, dp uint16, drapeaux byte, options, corps []byte) []byte {
	s := make([]byte, 20+len(options))
	gros.PutUint16(s, sp)
	gros.PutUint16(s[2:], dp)
	gros.PutUint32(s[4:], 1000)
	gros.PutUint32(s[8:], 7777)
	s[12], s[13] = byte(len(s)/4)<<4, drapeaux
	copy(s[20:], options)
	p := ip(tcp, de, vers, append(s, corps...))
	gros.PutUint16(p[36:], total(p[20:], pseudo(p)))
	return p
}

func dgram(de, vers string, sp, dp uint16, corps []byte) []byte {
	s := make([]byte, 8)
	gros.PutUint16(s, sp)
	gros.PutUint16(s[2:], dp)
	gros.PutUint16(s[4:], uint16(8+len(corps)))
	p := ip(udp, de, vers, append(s, corps...))
	c := total(p[20:], pseudo(p))
	if c == 0 {
		c = 0xffff // 0 voudrait dire « sans somme » (RFC 768)
	}
	gros.PutUint16(p[26:], c)
	return p
}

func erreur(de, vers string, cite []byte) []byte {
	s := append([]byte{3, 3, 0, 0, 0, 0, 0, 0}, cite...)
	gros.PutUint16(s[2:], total(s, 0))
	return ip(icmp, de, vers, s)
}

// juste : toutes les sommes sont bonnes, comme les vérifiera le noyau.
func juste(t *testing.T, p []byte) {
	t.Helper()
	if x := total(p[:20], 0); x != 0 {
		t.Fatalf("somme IP fausse : %x", x)
	}
	switch p[9] {
	case tcp, udp:
		if x := total(p[20:], pseudo(p)); x != 0 {
			t.Fatalf("somme %d fausse : %x", p[9], x)
		}
	case icmp:
		if x := total(p[20:], 0); x != 0 {
			t.Fatalf("somme ICMP fausse : %x", x)
		}
	}
}

func bouts(t *testing.T, p []byte, de, vers string) {
	t.Helper()
	a, _ := netip.AddrFromSlice(p[12:16])
	b, _ := netip.AddrFromSlice(p[16:20])
	if a.String() != de || b.String() != vers {
		t.Fatalf("%v → %v, attendu %s → %s", a, b, de, vers)
	}
}

func sort(t *testing.T, x *Tun, p []byte) []byte {
	t.Helper()
	if ok, _ := x.sortant(p); !ok {
		t.Fatal("paquet écarté")
	}
	juste(t, p)
	return p
}

func entre(t *testing.T, x *Tun, p []byte) []byte {
	t.Helper()
	if !x.entrant(p) {
		t.Fatal("paquet écarté")
	}
	juste(t, p)
	return p
}

func TestAllerRetour(t *testing.T) {
	x := neuf(t, "1320")
	for i := range 2000 {
		corps := make([]byte, rand.Intn(900))
		rand.Read(corps)
		sp := uint16(1024 + i)
		p := sort(t, x, seg(ici, site, sp, 443, syn, nil, nil))
		bouts(t, p, la, site)
		bouts(t, entre(t, x, seg(site, la, 443, sp, ack, nil, corps)), site, ici)
		p = sort(t, x, dgram(ici, site, sp, 4433, corps))
		bouts(t, p, la, site)
		if !bytes.Equal(p[28:], corps) {
			t.Fatal("contenu modifié")
		}
	}
}

func TestDNS(t *testing.T) {
	x := neuf(t, "1320")
	bouts(t, sort(t, x, dgram(ici, dnsIci, 4000, 53, []byte("question"))), la, dnsLa)
	bouts(t, entre(t, x, dgram(dnsLa, la, 53, 4000, []byte("réponse"))), dnsIci, ici)
	bouts(t, sort(t, x, seg(ici, dnsIci, 4001, 53, syn, nil, nil)), la, dnsLa)
	bouts(t, entre(t, x, seg(dnsLa, la, 53, 4001, syn|ack, nil, nil)), dnsIci, ici)
	// Le DNS du fournisseur visé pour lui-même : sa réponse garde son adresse.
	bouts(t, sort(t, x, dgram(ici, dnsLa, 4002, 53, nil)), la, dnsLa)
	bouts(t, entre(t, x, dgram(dnsLa, la, 53, 4002, nil)), dnsLa, ici)
	// Port repris ensuite pour lui-même.
	sort(t, x, dgram(ici, dnsLa, 4000, 53, nil))
	bouts(t, entre(t, x, dgram(dnsLa, la, 53, 4000, nil)), dnsLa, ici)
}

func TestErreursICMP(t *testing.T) {
	x := neuf(t, "1320")
	q := sort(t, x, dgram(ici, dnsIci, 4000, 53, []byte("question!")))
	p := entre(t, x, erreur(dnsLa, la, bytes.Clone(q[:28])))
	bouts(t, p, dnsIci, ici)
	bouts(t, p[28:], ici, dnsIci)
	if total(p[28:48], 0) != 0 {
		t.Fatal("somme du paquet cité fausse")
	}
	// Dans l'autre sens : port fermé chez nous.
	r := entre(t, x, dgram(site, la, 443, 5000, []byte("tard")))
	p = sort(t, x, erreur(ici, site, bytes.Clone(r[:28])))
	bouts(t, p, la, site)
	bouts(t, p[28:], site, la)
}

func TestEcho(t *testing.T) {
	x := neuf(t, "1320")
	e := func(genre byte, de, vers string) []byte {
		s := []byte{genre, 0, 0, 0, 0x12, 0x34, 0, 1}
		gros.PutUint16(s[2:], total(s, 0))
		return ip(icmp, de, vers, s)
	}
	bouts(t, sort(t, x, e(8, ici, dnsIci)), la, dnsLa)
	bouts(t, entre(t, x, e(0, dnsLa, la)), dnsIci, ici)
}

func TestSegmentsBornes(t *testing.T) {
	x := neuf(t, "1320")
	for _, o := range [][]byte{{2, 4, 0x21, 0x0c}, {1, 2, 4, 0x21, 0x0c, 0, 0, 0}} { // aligné ou non
		p := sort(t, x, seg(ici, site, 4000, 443, syn, o, nil))
		if i := 40 + bytes.IndexByte(o, 2); gros.Uint16(p[i+2:]) != 1280 {
			t.Fatalf("MSS %d", gros.Uint16(p[i+2:]))
		}
		entre(t, x, seg(site, la, 443, 4000, syn|ack, o, nil))
	}
	p := sort(t, x, seg(ici, site, 4000, 443, syn, []byte{2, 4, 2, 0}, nil))
	if gros.Uint16(p[42:]) != 512 {
		t.Fatal("un petit MSS ne doit pas grandir")
	}
}

func TestTropGrand(t *testing.T) {
	x := neuf(t, "1320")
	ok, r := x.sortant(dgram(ici, site, 4000, 443, make([]byte, 1400)))
	if ok || r == nil {
		t.Fatal("un paquet trop grand doit être refusé, avec une réponse")
	}
	juste(t, r)
	bouts(t, r, site, ici)
	if r[20] != 3 || r[21] != 4 || gros.Uint16(r[26:]) != 1320 {
		t.Fatalf("réponse : % x", r[20:28])
	}
	bouts(t, r[28:], ici, site)
	sort(t, x, dgram(ici, site, 4000, 443, make([]byte, 1320-28)))
}

func TestConnexionDUnAutreTunnel(t *testing.T) {
	x := neuf(t, "1320")
	ok, r := x.sortant(seg(ici, site, 4000, 443, ack, nil, []byte("suite")))
	if ok || r == nil {
		t.Fatal("elle montrerait au site une seconde adresse")
	}
	juste(t, r)
	bouts(t, r, site, ici)
	if r[33] != rst || gros.Uint32(r[24:]) != 7777 {
		t.Fatalf("RST attendu : % x", r[20:])
	}
}

func TestSansSomme(t *testing.T) {
	x := neuf(t, "1320")
	p := dgram(ici, site, 4000, 4433, []byte("x"))
	gros.PutUint16(p[26:], 0)
	if ok, _ := x.sortant(p); !ok || gros.Uint16(p[26:]) != 0 {
		t.Fatal("un datagramme sans somme doit le rester")
	}
}

func TestFragments(t *testing.T) {
	x := neuf(t, "1320")
	p := ip(udp, ici, site, bytes.Repeat([]byte{0xab}, 64))
	gros.PutUint16(p[6:], 100) // la suite d'un paquet : pas d'en-tête UDP
	gros.PutUint16(p[10:], 0)
	gros.PutUint16(p[10:], total(p[:20], 0))
	if ok, _ := x.sortant(p); !ok || total(p[:20], 0) != 0 {
		t.Fatal("fragment mal traduit")
	}
	bouts(t, p, la, site)
	if !bytes.Equal(p[20:], bytes.Repeat([]byte{0xab}, 64)) {
		t.Fatal("contenu d'un fragment modifié")
	}
}

func TestQUICDUnAutreTunnel(t *testing.T) {
	x := neuf(t, "1320")
	ok, r := x.sortant(dgram(ici, site, 4000, 443, []byte{0x5a, 1, 2, 3}))
	if ok || r == nil || r[20] != 3 || r[21] != 3 {
		t.Fatal("la suite d'une connexion QUIC d'un autre tunnel doit être refusée")
	}
	juste(t, r)
	sort(t, x, dgram(ici, site, 4000, 443, []byte{0xc3, 1, 2, 3})) // ouverture
	sort(t, x, dgram(ici, site, 4000, 443, []byte{0x5a, 1, 2, 3}))
	sort(t, x, dgram(ici, site, 4001, 9999, []byte{0x5a, 1, 2, 3})) // pas QUIC
}

// Le DNS du fournisseur, en fragments : tous gardent la même adresse.
func TestFragmentsDuDNS(t *testing.T) {
	x := neuf(t, "1320")
	for port, vise := range map[uint16]string{4000: dnsIci, 4001: dnsLa} {
		sort(t, x, dgram(ici, vise, port, 53, nil))
		tout := dgram(dnsLa, la, 53, port, make([]byte, 2000))[20:]
		for i, s := range [][]byte{tout[:1200], tout[1200:]} {
			p := ip(udp, dnsLa, la, s)
			gros.PutUint16(p[4:], port)
			gros.PutUint16(p[6:], uint16(i*1200/8|(1-i)<<13))
			gros.PutUint16(p[10:], 0)
			gros.PutUint16(p[10:], total(p[:20], 0))
			if !x.entrant(p) {
				t.Fatal("fragment écarté")
			}
			bouts(t, p, vise, ici)
		}
	}
}

func TestRefuses(t *testing.T) {
	x := neuf(t, "1320")
	if ok, _ := x.sortant(dgram("192.168.1.20", site, 1, 2, nil)); ok {
		t.Fatal("l'adresse du Wi-Fi ne doit pas partir chez le fournisseur")
	}
	if x.entrant(dgram(site, "10.2.0.9", 1, 2, nil)) {
		t.Fatal("pas pour nous")
	}
	for _, r := range []string{"", "a b c d 1320", ici + " " + dnsIci + " " + la + " ::1 1320", ici + " " + dnsIci + " " + la + " " + dnsLa + " 10"} {
		if _, err := Nouveau(nil, r); err == nil {
			t.Fatalf("règles acceptées : %q", r)
		}
	}
}

// N'importe quels octets : jamais d'accès hors du paquet.
func FuzzPaquet(f *testing.F) {
	f.Add(seg(ici, site, 1, 2, syn, []byte{2, 4, 0x21, 0x0c}, nil))
	f.Add(dgram(site, la, 1, 2, []byte("x")))
	f.Add(erreur(site, la, dgram(la, site, 1, 2, nil)))
	f.Fuzz(func(t *testing.T, p []byte) {
		x := neuf(t, "1320")
		q := bytes.Clone(p)
		if len(p) >= 20 {
			gros.PutUint32(p[12:], x.ici)
			gros.PutUint32(q[16:], x.la)
		}
		x.sortant(p)
		x.entrant(q)
	})
}

func BenchmarkSortant(b *testing.B) {
	x := neuf(b, "1320")
	x.sortant(seg(ici, site, 4000, 443, syn, nil, nil))
	m := seg(ici, site, 4000, 443, ack, nil, make([]byte, 1200))
	p := make([]byte, len(m))
	for b.Loop() {
		copy(p, m)
		x.sortant(p)
	}
}
