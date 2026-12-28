#!/usr/bin/env python3
"""Essais de porte-tor sur PC, sans root : un vrai tun dans un espace réseau
neuf, et un faux Tor (SOCKS5) qui refuse, traîne ou coupe à la demande.

    unshare -rn outils/essai-porte.py porte/target/release/porte-tor
    unshare -rnm outils/essai-porte.py porte/target/release/porte-tor SOCKET_DE_TOR
"""
import fcntl, hashlib, os, random, resource, socket, struct, subprocess, sys, tempfile, threading, time

BINAIRE, VRAI = sys.argv[1], (sys.argv[2:] or [None])[0]
GROUPE = int(os.environ.get("GROUPE", -1))   # 0 à 3 : une partie des essais
DNS = "198.18.0.1"
dossier = tempfile.mkdtemp()
demandes = []                              # (identité, destination, port)
bloc = random.Random(1).randbytes(1 << 20)


def lire(c, n):
    t = b""
    while len(t) < n:
        m = c.recv(n - len(t))
        if not m: raise EOFError
        t += m
    return t


def client(c):
    try:
        assert lire(c, 3) == b"\x05\x01\x02"; c.sendall(b"\x05\x02")
        _, n = lire(c, 2); qui = lire(c, n).decode(); lire(c, lire(c, 1)[0]); c.sendall(b"\x01\x00")
        genre = lire(c, 4)[3]
        ou = socket.inet_ntoa(lire(c, 4)) if genre == 1 else lire(c, lire(c, 1)[0]).decode()
        port, = struct.unpack("!H", lire(c, 2))
        demandes.append((qui, ou, port))
        if ou == "refus.net": c.sendall(b"\x05\x05\x00\x01" + bytes(6)); return
        if ou == "muet.net": time.sleep(30); return
        if ou == "coupe.net": return
        if ou == "lent.net": time.sleep(4)
        # Réponse et premières données d'un seul coup : rien ne doit se perdre.
        ok = b"\x05\x00\x00\x01" + bytes(6)
        if ou == "banniere.net": c.sendall(ok + b"bonjour\n"); time.sleep(.2); return
        c.sendall(ok)
        if ou == "9.9.9.9":
            n, = struct.unpack("!H", lire(c, 2)); q = lire(c, n)
            r = q[:2] + b"\x81\x80" + q[4:6] + b"\x00\x01" + q[8:] + b"\xc0\x0c\x00\x10\x00\x01" + bytes(4)
            t = b"gros" * 300 if b"gros" in q else b"petit"
            t = b"".join(bytes([len(m)]) + m for m in (t[i:i + 200] for i in range(0, len(t), 200)))
            r += struct.pack("!H", len(t)) + t
            c.sendall(struct.pack("!H", len(r)) + r); return
        if ou == "source.net":
            for _ in range(200): c.sendall(bloc)
            return
        if ou == "puits.net":
            h = hashlib.sha256(); reste = 100 << 20
            while reste: m = c.recv(65536); assert m; h.update(m); reste -= len(m)
            c.sendall(h.digest()); return
        if ou == "tardif.net":                  # répond après la fin de l'écriture
            c.recv(100); time.sleep(3); c.sendall(b"tard"); time.sleep(1); c.sendall(b"if"); return
        while m := c.recv(65536): c.sendall(m)
    except (EOFError, OSError):
        pass
    finally:
        c.close()


def faux_tor(chemin):
    s = socket.socket(socket.AF_UNIX); s.bind(chemin); s.listen(1000)
    while True:
        c, _ = s.accept(); threading.Thread(target=client, args=(c,), daemon=True).start()


def sh(c): subprocess.run(c, shell=True, check=True)


chemin = VRAI or dossier + "/socks"
if not VRAI: threading.Thread(target=faux_tor, args=(chemin,), daemon=True).start()
tun = os.open("/dev/net/tun", os.O_RDWR)
fcntl.ioctl(tun, 0x400454CA, struct.pack("16sH", b"tun0", 0x1001))
sh("ip link set lo up; ip addr add 10.111.222.1/32 dev tun0; ip link set tun0 mtu 8500 up; ip route add default dev tun0")
if VRAI:
    open(dossier + "/resolv", "w").write(f"nameserver {DNS}\n")
    sh(f"mount --bind {dossier}/resolv $(realpath /etc/resolv.conf)")

p = subprocess.Popen([BINAIRE, "--socks", chemin, "--tun", dossier + "/tun", "--applications"],
                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, bufsize=1)
# 700 connexions, des deux côtés ; après le lancement : le programme garde la limite d'origine.
plafond = resource.getrlimit(resource.RLIMIT_NOFILE)[1]; resource.setrlimit(resource.RLIMIT_NOFILE, (plafond, plafond))
assert p.stdout.readline() == "attend\n"
s = socket.socket(socket.AF_UNIX); s.connect(dossier + "/tun"); socket.send_fds(s, [b"x"], [tun]); s.close()
assert p.stdout.readline() == "pret\n"
etats, uid = [], 10000


def service():
    for l in p.stdout:
        m = l.split()
        if m[0] == "uid": p.stdin.write(f"uid {m[1]} {uid}\n")
        elif m[0] == "etat": etats.append(list(map(int, m[1:])))


threading.Thread(target=service, daemon=True).start()


def etat():
    n = len(etats); p.stdin.write("etat\n")
    while len(etats) == n: time.sleep(.01)
    return etats[-1]


def cpu(): return sum(map(int, open(f"/proc/{p.pid}/stat").read().rsplit(")")[1].split()[11:13])) / 100
def memoire(): return int(next(l for l in open(f"/proc/{p.pid}/status") if l.startswith("VmRSS")).split()[1]) // 1024


def requete(nom, genre=1, edns=False):
    q = b"\xab\xcd\x01\x00\x00\x01" + bytes(5) + (b"\x01" if edns else b"\0")
    q += b"".join(bytes([len(m)]) + m.encode() for m in nom.split(".")) + b"\0" + struct.pack("!HH", genre, 1)
    return q + (b"\0\0\x29\x10\0" + bytes(6) if edns else b"")


def dns(nom, genre=1, serveur=DNS, edns=False):
    u = socket.socket(type=socket.SOCK_DGRAM); u.settimeout(5)
    for reste in 3, 2, 1, 0:                 # comme un vrai résolveur : l'UDP peut se perdre
        u.sendto(requete(nom, genre, edns), (serveur, 53))
        try: r, de = u.recvfrom(5000); break
        except TimeoutError:
            if not reste: raise
    assert de == (serveur, 53) and r[:2] == b"\xab\xcd", (de, r)
    return r


def ip(nom): return socket.inet_ntoa(dns(nom)[-4:])


def joindre(nom, port=443, delai=20):
    c = socket.create_connection((ip(nom), port), delai); c.settimeout(delai); return c


def tout(c):
    t = b""
    while m := c.recv(1 << 20): t += m
    return t


def essai(nom, f):
    global rates
    t = time.time()
    try: d = f() or ""; print(f"ok     {nom} ({time.time() - t:.1f} s) {d}", flush=True)
    except Exception as e: rates += 1; print(f"ÉCHEC  {nom} : {type(e).__name__} {e}", flush=True)


rates = 0


def leve(quoi, f):
    try: f()
    except quoi: return
    raise AssertionError(f"pas de {quoi.__name__}")


# ── Avec le faux Tor ─────────────────────────────────────────────────────────
def echo():
    c = joindre("Echo.net"); c.sendall(b"abc"); assert c.recv(10) == b"abc"
    assert demandes[-1] == ("app10000", "echo.net", 443), demandes[-1]


def par_application():
    global uid
    uid = 10077; joindre("echo.net").close(); uid = 10000
    assert demandes[-1][0] == "app10077"


def directe():
    c = socket.create_connection(("1.2.3.4", 5222), 5); c.close()
    assert demandes[-1] == ("app10000", "1.2.3.4", 5222)


def refus():
    for n in "refus.net", "coupe.net": leve(ConnectionRefusedError, lambda: joindre(n))
    leve(ConnectionRefusedError, lambda: socket.create_connection((DNS, 853), 5))
    leve(ConnectionRefusedError, lambda: socket.create_connection(("198.19.255.254", 80), 5))
    n = len(demandes)
    leve(OSError, lambda: socket.create_connection(("198.19.255.254", 80), 5)); assert len(demandes) == n


def lent():
    t = time.time(); c = joindre("lent.net"); assert 3.9 < time.time() - t < 6
    c.sendall(b"x"); assert c.recv(1) == b"x"


def attente():
    """Tor ne répond pas : l'attente ne doit rien coûter."""
    c = socket.socket(); c.setblocking(False); c.connect_ex((ip("muet.net"), 80))
    time.sleep(.2); u = cpu(); time.sleep(3); assert cpu() - u < .1, f"tourne à vide : {cpu() - u}"; c.close()


def abandon():
    c = socket.socket(); c.settimeout(1); a = ip("muet.net"); avant = etat()[3]
    leve(TimeoutError, lambda: c.connect((a, 80))); c.close()
    return f"restent {etat()[3] - avant}"


def source():
    c = joindre("source.net", delai=60); t = time.time(); u = cpu(); h = hashlib.sha256(); n = 0
    while m := c.recv(1 << 20): h.update(m); n += len(m)
    v = hashlib.sha256()
    for _ in range(200): v.update(bloc)
    assert n == 200 << 20 and h.digest() == v.digest(), n
    return f"{n * 8 / 1e6 / (time.time() - t):.0f} Mbit/s, processeur {cpu() - u:.2f} s"


def puits():
    c = joindre("puits.net", delai=60); t = time.time()
    for _ in range(100): c.sendall(bloc)
    h = hashlib.sha256()
    for _ in range(100): h.update(bloc)
    assert lire(c, 32) == h.digest()
    return f"{(100 << 20) * 8 / 1e6 / (time.time() - t):.0f} Mbit/s"


def lecteur_lent():
    """L'application ne lit pas : rien ne doit tourner à vide ni se perdre."""
    c = joindre("source.net", delai=60); time.sleep(1); u = cpu(); time.sleep(3); u = cpu() - u
    assert u < .1, f"tourne à vide : {u} s"
    n = 0
    while m := c.recv(1 << 20): n += len(m)
    assert n == 200 << 20, n


def moitie():
    c = joindre("tardif.net"); c.sendall(b"GET"); c.shutdown(socket.SHUT_WR); assert tout(c) == b"tardif"


def banniere():
    for _ in range(50): assert tout(joindre("banniere.net")) == b"bonjour\n"


def foule():
    rates = []
    def un(i):
        try:
            c = joindre("echo.net"); m = os.urandom(100_000)
            threading.Thread(target=c.sendall, args=(m,)).start()
            assert lire(c, len(m)) == m; c.close()
        except Exception as e: rates.append(repr(e))
    f = [threading.Thread(target=un, args=(i,)) for i in range(400)]
    [x.start() for x in f]; [x.join() for x in f]
    assert not rates, (len(rates), rates[:3])


def limite():
    a = ip("echo.net"); l = []
    def ouvrir():
        for _ in range(700): l.append(socket.create_connection((a, 80), 5))
    leve(ConnectionRefusedError, ouvrir); n = len(l); m = memoire(); [c.close() for c in l]
    assert 300 < n <= 512, n
    return f"{n} connexions, {m} Mo"


def nettoyage():
    time.sleep(13); e = etat(); assert e[3] <= 1, e; return f"{memoire()} Mo"


def couper():
    c = joindre("echo.net"); c.sendall(b"a"); c.recv(1); p.stdin.write("couper\n")
    leve(ConnectionResetError, lambda: c.recv(1)); joindre("echo.net").close()


def genres():
    assert dns("a.net", 28)[6:8] == b"\0\0" and dns("a.net", 65)[3] & 15 == 0
    assert dns("imprimante.local")[3] & 15 == 3 and dns("espace refuse.net")[3] & 15 == 3
    n = len(demandes); assert dns("x.onion", 16)[6:8] == b"\0\0" and len(demandes) == n
    assert ip("a.net") == ip("A.NET") != ip("b.net")
    assert dns("b.net", serveur="8.8.8.8")[-4:] == dns("b.net")[-4:]       # DNS imposé par une application


def autres_genres():
    assert b"petit" in dns("a.net", 16) and demandes[-1] == ("dns", "9.9.9.9", 53)
    assert dns("gros.net", 16)[2] & 2                                      # tronquée
    assert b"gros" in dns("gros.net", 16, edns=True)
    c = socket.create_connection((DNS, 53), 5); q = requete("gros.net", 16)
    c.sendall(struct.pack("!H", len(q)) + q); assert len(tout(c)) > 1200


def udp():
    u = socket.socket(type=socket.SOCK_DGRAM); u.settimeout(2); u.connect((ip("a.net"), 443)); u.send(b"quic")
    t = time.time(); leve(ConnectionRefusedError, lambda: u.recv(10)); assert time.time() - t < .2


def bruit():
    """Paquets au hasard : le programme ne doit ni mourir ni garder de traces."""
    s = socket.socket(socket.AF_INET, socket.SOCK_RAW, socket.IPPROTO_RAW); r = random.Random(5)
    for i in range(60_000):
        t = struct.pack("!HHIIBBHHH", r.randrange(1, 60000), r.randrange(65536), r.getrandbits(32), 0,
                        r.randrange(16) << 4, r.randrange(256) & ~2 | (i % 500 == 0) * 2, 500, 0, 0) + r.randbytes(r.randrange(60))
        e = struct.pack("!BBHHHBBH4s4s", 69, 0, 0, 0, 0, 64, r.choice([6, 6, 17, 1, 50]), 0,
                        socket.inet_aton("10.111.222.1"), struct.pack("!I", r.choice([0xC6120000 | r.randrange(400), r.randrange(1 << 24, 200 << 24)])))
        try: s.sendto(e + t, (socket.inet_ntoa(e[16:20]), 0))
        except OSError: pass
    time.sleep(1); assert p.poll() is None, "mort"; echo()


def repos():
    v = open(f"/proc/{p.pid}/status").read().split("voluntary_ctxt_switches:")[1].split()[0]
    time.sleep(5); w = open(f"/proc/{p.pid}/status").read().split("voluntary_ctxt_switches:")[1].split()[0]
    assert int(w) - int(v) <= 2, (v, w)
    return f"{int(w) - int(v)} réveils en 5 s"


def mort_du_service():
    p.stdin.close(); assert p.wait(3) == 1


# ── Avec le vrai Tor ─────────────────────────────────────────────────────────
def curl(*a, delai=60):
    r = subprocess.run(["curl", "-sS", "-m", str(delai), *a], capture_output=True, text=True)
    assert r.returncode == 0, r.stderr.strip()
    return r.stdout


if VRAI:
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
    def est_tor(): assert '"IsTor":true' in curl("https://check.torproject.org/api/ip"), "pas Tor"
    essai("sortie par Tor", est_tor)
    def onion():                             # curl refuse ces noms de lui-même
        n = "2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion"
        c = joindre(n, 80, 60); c.sendall(f"GET /index.html HTTP/1.0\r\nHost: {n}\r\n\r\n".encode())
        t = tout(c); assert b" 200 " in t[:20], t[:80]; return f"{len(t)} octets"
    essai("adresse .onion", onion)
    essai("enregistrement MX", lambda: f"{dns('torproject.org', 15)[7]} réponse(s)")
    def debit():
        t = time.time(); curl("https://speed.cloudflare.com/__down?bytes=10000000", "-o", "/dev/null", "-w", "%{size_download}"); return f"{80 / (time.time() - t):.1f} Mbit/s"
    essai("10 Mo", debit)
    def circuits():
        global uid
        s = set()
        for uid in range(10100, 10106): s.add(curl("https://check.torproject.org/api/ip"))
        assert len(s) > 1, s; return f"{len(s)} sorties pour 6 applications"
    essai("une sortie par application", circuits)
    essai("latence", lambda: f"{etat()[2]} ms")
else:
    essais = [("écho", echo), ("une identité par application", par_application), ("adresse IP directe", directe),
                 ("refus annoncés", refus), ("Tor lent à répondre", lent), ("attente sans tourner à vide", attente), ("application qui abandonne", abandon),
                 ("200 Mo reçus", source), ("100 Mo envoyés", puits), ("application qui ne lit pas", lecteur_lent),
                 ("fin d'écriture puis réponse", moitie), ("données collées à la réponse", banniere),
                 ("400 connexions à la fois", foule), ("DNS factice", genres), ("autres questions DNS", autres_genres),
                 ("UDP refusé aussitôt", udp), ("trop de connexions", limite), ("tout couper", couper),
                 ("paquets au hasard", bruit), ("rien ne reste", nettoyage), ("au repos", repos),
                 ("service disparu", mort_du_service)]
    if GROUPE >= 0:                          # les trois derniers vont avec chaque groupe
        essais = [e for i, e in enumerate(essais[:-3]) if i % 4 == GROUPE] + essais[-3:]
    for n, f in essais: essai(n, f)
print("tout est bon" if not rates else f"{rates} échec(s)")
sys.exit(bool(rates))
