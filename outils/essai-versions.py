#!/usr/bin/env python3
"""Parcours complet de l'application sur un émulateur neuf, pour une version
d'Android.  Tor réel ; faux fournisseur VPN : outils/banc/serveur.sh.

    outils/essai-versions.py API PORT ETAT_DU_BANC LISTE_DES_SORTIES DOSSIER

LISTE_DES_SORTIES : https://check.torproject.org/torbulkexitlist
SEULS=motif : seulement ces essais ; GARDER=1 : laisse l'émulateur allumé ; REPRENDRE=1 : s'en resservir ;
FOIS=n : chaque essai n fois ; JOURNAL=1 : journal de l'application après un échec.
ABI=arm64-v8a : programmes ARM, sur une image « google_apis » (elle les traduit).
Une ligne par essai ; une capture d'écran par étape dans DOSSIER.
"""
import base64, html, os, re, subprocess, sys, time

API, PORT, BANC, SORTIES, DOSSIER = int(sys.argv[1]), sys.argv[2], sys.argv[3], set(open(sys.argv[4]).read().split()), sys.argv[5]
SDK, APP = os.environ["ANDROID_HOME"], "org.katakomba.android"
APK = "app/build/outputs/apk/release/app-release.apk"
ABI = ["--abi", os.environ["ABI"]] if os.environ.get("ABI") else []
SERIE, AVD = f"emulator-{PORT}", f"kk{API}"
rates, reelle = 0, None


def lance(*c, delai=30, entree=None):
    try: return subprocess.run(c, capture_output=True, text=True, errors="replace", timeout=delai, input=entree).stdout.strip()
    except subprocess.TimeoutExpired: return ""


def adb(*c, **k): return lance("adb", "-s", SERIE, *c, **k)
def sh(c, **k): return adb("shell", c, **k)
def photo(nom): open(f"{DOSSIER}/{API}-{nom}.png", "wb").write(subprocess.run(["adb", "-s", SERIE, "exec-out", "screencap", "-p"], capture_output=True, timeout=30).stdout)


def ecran():
    """[(texte, description, x, y)] de ce qui est affiché."""
    for _ in range(3):
        # Hors de /sdcard : il ferait bouger la liste des fichiers récents.
        sh("rm -f /data/local/tmp/u.xml; uiautomator dump /data/local/tmp/u.xml")
        x = sh("cat /data/local/tmp/u.xml")
        if "<node" in x: break
    r = []
    for n in re.findall(r"<node [^>]*>", x):
        a = {k: html.unescape(v) for k, v in re.findall(r'([\w-]+)="([^"]*)"', n)}
        b = list(map(int, re.findall(r"-?\d+", a["bounds"])))
        r.append((a["text"], a["content-desc"], (b[0] + b[2]) // 2, (b[1] + b[3]) // 2))
    return r


def textes(): return [t for t, *_ in ecran() if t]


def tape(motif, delai=8, obligatoire=True):
    fin = time.time() + delai
    while True:
        vus = ecran()
        # Le lanceur d'un émulateur lent « ne répond pas » : sans rapport avec l'application.
        if any("isn't responding" in t and "Katakomba" not in t for t, *_ in vus): motif_vu, vus = motif, [v for v in vus if v[0] == "Wait"]
        else: motif_vu = None
        for t, d, x, y in vus:
            if motif_vu: sh(f"input tap {x} {y}"); time.sleep(1); break
            if re.fullmatch(motif, t) or re.fullmatch(motif, d):
                sh(f"input tap {x} {y}"); time.sleep(.8); return True
        if time.time() > fin:
            if obligatoire: photo("introuvable"); raise AssertionError(f"« {motif} » introuvable : {textes()[:12]}")
            return False


def ouvre():
    sh(f"am start -W -f 0x10008000 -n {APP}/.MainActivity"); time.sleep(1)
    if any("isn't responding" in t or "keeps stopping" in t for t in textes()): tape("Wait|Close app", 2, False)


def journal():
    ouvre(); tape("Settings"); sh("input swipe 500 1500 500 300 200"); time.sleep(.7); tape("Log"); return textes()


PHASES = {"Off", "Starting Tor", "Opening the tunnel", "Protected", "Reconnecting", "No network", "Network denied"}
def phase(): return next((t for t in textes() if t in PHASES), "?")


def attends(quoi, delai, pas=.5):
    t = time.time()
    while time.time() - t < delai:
        if r := quoi(): return r, time.time() - t
        time.sleep(pas)
    raise AssertionError(f"rien en {delai} s ; écran : {phase()}")


def http(hote, chemin="/", uid=2000): return sh(f"su {uid} /data/local/tmp/sonde http {hote} {chemin}", delai=25)
def adresse(uid=2000): return next(iter(re.findall(r"^\d+\.\d+\.\d+\.\d+$", http("api.ipify.org", uid=uid), re.M)), None)
def ping(): return "1 received" in sh("ping -c1 -W2 10.64.0.1")
def tourne(p): return sh(f"pidof {p} || pgrep -x {p}").split()   # pgrep : programme ARM traduit


def dans_le_tunnel():
    """Android ouvre le tunnel, puis y mène le trafic : 50 ms après, jusqu'à 260 si le
    processeur est chargé.  Avant, l'adresse vue est la vraie ; au-delà d'une seconde, fuite."""
    attends(lambda: "dev tun0" in sh("ip route get 1.1.1.1 uid 2000"), 1, .05)


def sortie(delai=60):
    ip, t = attends(adresse, delai)
    assert ip != reelle, "VRAIE ADRESSE vue : fuite"
    assert ip in SORTIES, f"{ip} : ni la vraie adresse, ni une sortie de Tor connue (liste trop vieille ?)"
    return f"{t:.1f} s"


def essai(nom, f):
    global rates
    try: d = f() or ""; print(f"ok     {nom} {d}", flush=True)
    except Exception as e:
        rates += 1; print(f"ÉCHEC  {nom} : {type(e).__name__} {str(e)[:300]}", flush=True)
        try: photo("echec-" + re.sub(r"\W+", "-", nom))
        except Exception: pass
        if os.environ.get("JOURNAL"):
            try: print("      " + "\n      ".join(journal()), flush=True)
            except Exception as e: print("      journal illisible :", e, flush=True)


def demarre():
    attends(lambda: sh("getprop sys.boot_completed") == "1", 180, 2)
    adb("root"); time.sleep(2); adb("wait-for-device")
    attends(lambda: "mCurrentFocus" in sh("dumpsys window | grep mCurrentFocus"), 60, 2)
    sh("input keyevent 82; wm dismiss-keyguard; settings put global hide_error_dialogs 1; settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0")


def installe():
    global reelle
    demarre()
    for f in "sonde", "debit": adb("push", f".cache/{f}", "/data/local/tmp/")
    sh("chmod 755 /data/local/tmp/sonde /data/local/tmp/debit")
    reelle = attends(adresse, 60)[0]
    r = adb("install", "-r", *ABI, APK, delai=120); assert "Success" in r, r
    if API >= 33: sh(f"pm grant {APP} android.permission.POST_NOTIFICATIONS")
    return "Android " + sh("getprop ro.build.version.release")


def tor_seul():
    ouvre(); photo("1-accueil"); tape("No VPN.*"); tape("Connect")
    tape("OK", 6, False); attends(lambda: tourne("libTor.so"), 20)
    dans_le_tunnel(); d = sortie(); ouvre(); assert phase() == "Protected", phase(); photo("2-tor"); return d


def isolement():
    a, b = attends(adresse, 20)[0], attends(lambda: adresse(0), 20)[0]
    if API < 29: return "sans objet avant Android 10 : " + ("même sortie" if a == b else "sorties différentes")
    assert a != b, "même sortie pour deux applications"


def onion():
    r = attends(lambda: http("2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion", "/index.html"), 45)[0]
    assert " 200 " in r[:20], r[:80]


def relais_muet():
    """Premier démarrage (sans annuaire), premier relais d'entrée injoignable."""
    ouvre(); tape("Disconnect"); attends(lambda: phase() == "Off", 10)
    d = f"/data/data/{APP}/files/tor"
    g = re.search(r"rsa_id=(\w+).*confirmed_idx=0", sh(f"cat {d}/state"))[1]
    ip = sh(f"grep '^r [^ ]* {base64.b64encode(bytes.fromhex(g)).decode().rstrip('=')} ' {d}/cached-microdesc-consensus").split()[5]
    sh(f"rm {d}/cached-microdescs*; iptables -I OUTPUT -d {ip} -j DROP")
    try:
        tape("Connect"); attends(lambda: tourne("libTor.so"), 20); r = sortie(90)
        assert int(sh(f"iptables -nvL OUTPUT | grep {ip}").split()[0]) > 0, "relais jamais appelé"
        ouvre(); assert phase() == "Protected", phase()
    finally: sh(f"iptables -D OUTPUT -d {ip} -j DROP")
    return r


def udp():
    r = sh("su 2000 /data/local/tmp/sonde udp 9.9.9.9 4433"); assert "refusé" in r, r; return r


def tue(p):
    def f():
        sh(f"pkill -9 {p}"); time.sleep(.5); d = sortie(40); assert tourne(p); return d
    return f


def avion():
    if API >= 30: bascule = lambda oui: sh(f"cmd connectivity airplane-mode {'enable' if oui else 'disable'}")
    else: bascule = lambda oui: sh(f"settings put global airplane_mode_on {int(oui)}; am broadcast -a android.intent.action.AIRPLANE_MODE --ez state {str(oui).lower()}")
    ouvre(); bascule(True)
    try: attends(lambda: phase() == "No network", 15)
    finally: bascule(False)
    return sortie(60)


def wifi():
    sh("svc wifi disable"); time.sleep(2)
    try: d = sortie(45)
    finally: sh("svc wifi enable")
    time.sleep(4); return f"{d}, puis {sortie(45)}"


def importe():
    adb("push", BANC + "/essai.conf", "/sdcard/Download/Onion.conf")
    sh("content call --uri content://media --method scan_volume --arg external_primary; am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/Onion.conf")
    ouvre(); tape("Servers"); tape("File"); time.sleep(1.5)
    if API == 30:   # ce sélecteur-là ignore les appuis, avec toute application
        attends(lambda: "Onion.conf" in textes(), 15)
        for _ in range(5):
            sh("input keyevent 61"); ecran(); sh("input keyevent 66"); time.sleep(2)
            if "PickActivity" not in sh("dumpsys window | grep mCurrentFocus"): break
    elif not tape("Onion.conf", 3, False):
        tape("Show roots"); tape("Downloads?"); tape("Onion.conf")
    time.sleep(1.5)
    d = attends(ping, 60)[1]; ouvre()
    assert phase() == "Protected" and "Onion" in textes(); photo("3-vpn")
    assert not tourne("libportetor.so") and tourne("libpontwg.so"); return f"{d:.1f} s"


def retour_tor():
    ouvre(); tape("Servers"); photo("4-serveurs"); tape("Tor"); d = sortie(40)
    assert tourne("libportetor.so") and not tourne("libpontwg.so"); return d


def application_tuee():
    sh("input keyevent 3"); time.sleep(1); sh(f"kill -9 $(pidof {APP})"); time.sleep(1)
    def revenu(): return tourne("libportetor.so")
    d = attends(revenu, 100, 2)[1]; dans_le_tunnel(); sortie(40); return f"relancée en {d:.0f} s"


def tuile():
    if API < 28: return "commande absente d'Android 8"
    c = APP + "/.Tuile"; sh(f"cmd statusbar add-tile {c}"); sh("cmd statusbar expand-settings"); time.sleep(2)
    sh(f"cmd statusbar click-tile {c}"); time.sleep(3); off = not tourne("libTor.so")
    # Éteint, le trafic sort en clair : ne mesurer qu'une fois le tunnel rouvert.
    sh(f"cmd statusbar click-tile {c}"); attends(lambda: tourne("libTor.so"), 20)
    try: dans_le_tunnel(); d = sortie(40)
    finally: sh("cmd statusbar collapse; input keyevent 3")   # le volet cacherait l'application aux essais suivants
    assert off, "un appui n'a pas arrêté le tunnel"; return d


def redemarrage():
    ouvre(); tape("Settings"); photo("5-reglages"); tape("Start with the phone"); sh("svc power reboot")   # « adb reboot » coupe trop vite : Android 14 en oublie l'accord VPN
    time.sleep(8); adb("wait-for-device", delai=90)
    demarre()
    # Avant cela, le trafic sort sans protection : seul le « blocage total » l'empêche.
    d = attends(lambda: tourne("libportetor.so"), 90)[1]; dans_le_tunnel(); sortie(40); return f"protégé {d:.0f} s après l'allumage"


def journal_traduit():
    """L'émulateur est en anglais : aucune phrase française, y compris celles du pont."""
    l = [t for t in journal() if not re.match(r"\d\d:", t)]; assert len(l) > 5, l
    reste = [t for t in l if re.search("[À-ÿ]| : ", t)]; assert not reste, reste
    return f"{len(l)} lignes à l'écran"


def deconnexion():
    ouvre(); tape("Disconnect"); attends(lambda: phase() == "Off", 10); assert not tourne("libTor.so")
    assert adresse() not in SORTIES


def plantages():
    r = sh("logcat -d -b all | grep 'ANR in org[.]katakomba'"); assert not r, r[:300]
    r = sh("logcat -d -b crash"); assert not re.search(r"Process: org\.katakomba|>>> \S*(katakomba|libTor|libpont|libporte)", r), r[-600:]


d = os.environ.get("AVDS", f"{DOSSIER}/avd"); os.makedirs(d, exist_ok=True); os.environ["ANDROID_AVD_HOME"] = d
if not os.environ.get("REPRENDRE"): lance("avdmanager", "create", "avd", "-f", "-n", AVD, "-k", f"system-images;android-{API};default;x86_64", "-d", "pixel", entree="no\n", delai=90)
emu = os.environ.get("REPRENDRE") or subprocess.Popen(["systemd-run", "--user", "-q", "--wait", f"--unit={AVD}", f"--setenv=ANDROID_AVD_HOME={d}", f"--setenv=ANDROID_SDK_ROOT={SDK}",
                        SDK + "/emulator/emulator", "-avd", AVD, "-port", PORT, "-no-window", "-no-audio", "-no-snapshot", "-no-boot-anim",
                        "-gpu", "swiftshader_indirect", "-cores", "2", "-memory", "2048"])
try:
    essai("installation", installe)
    if not rates:
        for n, f in [("Tor seul", tor_seul), ("un circuit par application", isolement), (".onion", onion), ("UDP", udp),
                     ("porte tuée", tue("libportetor.so")), ("Tor tué", tue("libTor.so")), ("Wi-Fi coupé, puis remis", wifi), ("mode avion", avion),
                     ("import d'un VPN", importe), ("retour à Tor", retour_tor), ("relais muet", relais_muet), ("application tuée", application_tuee), ("tuile", tuile), ("journal en anglais", journal_traduit),
                     ("redémarrage du téléphone", redemarrage), ("déconnexion", deconnexion), ("plantages", plantages)]:
            if re.search(os.environ.get("SEULS", ""), n):
                for _ in range(int(os.environ.get("FOIS", 1)) if n != "Tor seul" else 1): essai(n, f)
    print("tout est bon" if not rates else f"{rates} échec(s)", flush=True)
finally:
    if not os.environ.get("GARDER"): lance("adb", "-s", SERIE, "emu", "kill"); time.sleep(3); lance("systemctl", "--user", "stop", AVD)
sys.exit(bool(rates))
