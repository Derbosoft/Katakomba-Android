# Katakomba pour Android

[English](README.md) · **[Télécharger l'APK](https://github.com/Derbosoft/Katakomba-Android/releases/latest/download/katakomba-android.apk)** · [Versions](https://github.com/Derbosoft/Katakomba-Android/releases)

Tout le trafic du téléphone passe par WireGuard **à travers Tor**, comme
[Katakomba](https://github.com/Derbosoft/Katakomba) sous Linux, sans root.

```
applications ─► tun ─► wireguard-go ─UDP─► pont (Rust) ─► Tor ─► serveur VPN ─► Internet
applications ─► tun ─► porte (Rust) ─TCP─► Tor ─► Internet                      sans VPN
```

**Pas de VPN ? Tor seul suffit.** Choisir « Tor seul » sur le premier écran, et
ajouter un VPN plus tard si on en prend un. Voir [Tor seul](#tor-seul).

![Écrans de l'application](captures/ecrans.png)

- **Trajet** : le chemin d'un paquet, du téléphone à Internet, avec le logo du
  VPN et son protocole (WireGuard). Chaque étape s'allume à son tour, et un
  point passe quand des données circulent.
- **Serveurs** : autant que voulu, importés d'un fichier `.conf`, d'un QR code
  filmé ou d'une image de QR code.
- **Serveur de secours** : passe au suivant après 45 s sans réponse.
- **Circuit Tor** : latence affichée, changement d'un appui, ou automatique si
  elle dépasse un seuil.
- **Réglages** : démarrage avec le téléphone, alerte de coupure, accès au réseau
  local, batterie ou anonymat, pays de sortie évités. Le « ? » en haut les
  explique tous.
- Tuile dans les réglages rapides ; français et anglais.

**Reste un prototype** : essayé sur émulateur (Android 8 à 16, GrapheneOS 17), et
sur très peu de vrais téléphones (Tor seul, puis Proton, Mullvad et IVPN à
travers Tor). N'y confiez pas votre sécurité.

## Installer

Android 8 ou plus récent, puce ARM 64 bits.

1. Depuis le téléphone, ouvrir le lien « Télécharger l'APK » ci-dessus.
2. Ouvrir le fichier et accepter l'installation depuis cette source.
3. Importer le `.conf` ou le QR code WireGuard de son fournisseur (Proton,
   Mullvad, IVPN), ou choisir « Tor seul », puis appuyer sur le crâne.

Pour les mises à jour, [Obtainium](https://github.com/ImranR98/Obtainium) suit
ce dépôt : y ajouter `https://github.com/Derbosoft/Katakomba-Android`.

Empreinte SHA-256 du certificat de signature, à vérifier par exemple avec
[AppVerifier](https://github.com/soupslurpr/AppVerifier) :

```
org.katakomba.android
23:F2:6C:04:A1:2F:16:3A:A2:68:E1:A1:6A:30:AD:54:2D:E0:4C:7D:A0:94:E9:07:01:1B:DF:3A:B8:71:4D:7A
```

**GrapheneOS** : laisser l'autorisation « Network » accordée. Retirée, le
système fait croire à l'application que le réseau est absent ; Katakomba le
détecte, le dit, et garde le trafic bloqué.

GrapheneOS active aussi de lui-même « Bloquer les connexions sans VPN » à la
première connexion : une fois déconnecté, le téléphone n'a plus Internet du tout.
L'accueil le dit et mène au réglage.

## Tor seul

- Un circuit Tor par application (Android 10 et plus) : un relais de sortie ne
  peut pas deviner qu'elles viennent du même téléphone.
- Les noms de sites sont résolus par Tor, jamais par le téléphone. Les adresses
  `.onion` marchent dans toute application qui les accepte. Les questions DNS
  rares (MX, SRV, TXT…) vont à Quad9, à travers Tor.
- Tor ne transporte que du TCP : l'UDP est refusé. La plupart des appels et des
  jeux en ligne ne marchent pas.
- Les sites voient une sortie de Tor : certains la bloquent ou demandent un
  CAPTCHA. Sans HTTPS, le relais de sortie peut lire ce qui passe.
- Une application peut toujours vous identifier elle-même, par exemple si vous y
  êtes connecté. Pour naviguer anonymement, prendre le Navigateur Tor.
- Katakomba ne passe jamais d'un VPN à Tor seul sans vous.

| Pièce | Origine |
|---|---|
| Pont WireGuard → Tor | `pont/` de Katakomba, inchangé (sous-module `katakomba/`), OpenSSL lié dans le binaire |
| Porte tun → Tor (Tor seul) | `porte/`, Rust, pile TCP [smoltcp](https://github.com/smoltcp-rs/smoltcp) |
| Tor | binaire Android officiel du Tor Project, somme SHA-256 figée |
| WireGuard | `wg/` : `wireguard-go` officiel, à la version de l'application WireGuard pour Android, compilé ici avec une traduction d'adresses (`wg/traduction`) |
| Service, écrans | `app/`, Kotlin et Jetpack Compose |
| QR codes | CameraX et ZXing, sur le téléphone, sans service Google |

## Construire

Outils attendus sous `~/Android` (voir `outils/env.sh`) : JDK 21, SDK 37.2,
NDK 29, Rust 1.100.1 avec les cibles `aarch64-linux-android` et
`x86_64-linux-android`.

```bash
git submodule update --init
outils/natif.sh arm64-v8a            # téléphones
outils/natif.sh x86_64               # émulateur
. outils/env.sh && ./gradlew testDebugUnitTest lintDebug assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Sans clé de publication (`~/Android/cles/signature.properties`, ou le fichier
que désigne `KATAKOMBA_SIGNATURE`), l'APK est signé avec la clé de débogage.

## Fichiers `.conf` acceptés

Mêmes règles que Katakomba : Proton (Stealth), Mullvad (udp-over-tcp), IVPN
avec les commentaires `# Katakomba-…`. En plus : une adresse `.onion` comme
`Endpoint`, pour joindre son propre serveur udp-over-tcp. De plusieurs `DNS`, seul
le premier sert.

## Blocage hors tunnel

- Le tun est ouvert avant Tor et fermé en dernier, seulement sur demande : si
  Tor, le pont ou WireGuard tombe, le trafic est perdu, pas découvert.
- Android 14 oublie l'autorisation VPN si le téléphone s'éteint brutalement peu
  après qu'elle a été donnée : l'application ne démarre plus avec lui, il faut
  l'ouvrir et se reconnecter. Un redémarrage normal ne pose pas ce problème.
- De temps en temps, Android demande au DNS du réseau Wi-Fi ou mobile s'il sait
  chiffrer (« DNS privé », port 853). C'est le système, pas une application ; la
  demande ne contient aucun nom de site, et aucun VPN ne peut la retenir.
- Pas d'IPv6 dans le tunnel : Android le bloque alors entièrement.
- Le proxy et le contrôle de Tor sont des sockets Unix privées : aucune autre
  application ne peut s'en servir.
- Si Android tue l'application elle-même, elle se relance en une minute
  environ, téléphone éveillé. D'ici là, seul le réglage système « VPN
  permanent » + « Bloquer les connexions sans VPN » protège : à activer. Même
  avec lui, Android laisse sortir des requêtes DNS (mesuré sous Android 16),
  mais ni TCP, ni ping, ni IPv6.
- Changer de serveur, de fournisseur, ou passer d'un VPN à Tor seul ne rouvre
  jamais le tunnel *(0.6.0)* : Android garde la même interface, et `wg/traduction`
  met l'adresse et le DNS du fournisseur à la place des siens. Mesuré sous
  Android 16, sans le blocage total, 12 changements entre deux fournisseurs et
  Tor seul : 0 paquet en clair sur 30 000 (277 avec la 0.5.5).
- Les connexions TCP et QUIC ouvertes par le serveur précédent sont fermées au
  changement : un site ne voit pas la même passer d'une adresse à l'autre. Les
  autres échanges UDP continuent par le nouveau serveur.
- Seul le réglage « Réseau local » rouvre encore le tunnel. Android laisse alors
  passer le trafic en clair pendant 15 ms environ, sauf avec le blocage total.
- Après l'appui sur « Connecter », Android met 50 ms environ (jusqu'à 260 mesurées
  sur un émulateur chargé) à diriger le trafic vers le tunnel. Une connexion
  ouverte avant peut se terminer en dehors. Attendez « Protégé ».

## Essais sur émulateur

```bash
emulator -avd katakomba &
outils/banc/serveur.sh /un/dossier/prive   # faux fournisseur derrière un .onion
outils/fuites.sh                           # deux serveurs, Onion et se-got-wg-001 ; capture sur les interfaces physiques
outils/reseaux.sh 2                        # Wi-Fi ↔ mobile, mode avion
outils/fuites.sh tor                       # Tor seul ; « Tor » choisi dans l'application
```

`outils/essai-versions.py` crée un émulateur neuf pour une version d'Android et
y déroule tout seul le parcours complet : première connexion, relais muet,
processus tués, réseau coupé, import, tuile, redémarrage.

À chaque modification, GitHub relance les tests unitaires, lint, les essais de la
porte et de la traduction d'adresses, et la construction de l'APK
(`.github/workflows/tests.yml`). `outils/failles.py` y cherche les failles
connues de Go et de `wireguard-go` qui atteignent vraiment l'application.

La porte s'essaie aussi sur PC, sans émulateur ni root :

```bash
(cd porte && cargo test && cargo build --release)
unshare -rn outils/essai-porte.py porte/target/release/porte-tor
```

Le banc traverse le vrai réseau Tor sans compte VPN. Son débit n'est pas celui
d'un vrai fournisseur : un service `.onion` compte six relais au lieu de trois.

## Limites connues

- Peu de vrais téléphones essayés (arm64), en Wi-Fi seulement : Tor seul,
  Mullvad et IVPN à travers Tor sur un Galaxy A10 (LineageOS 24 non officiel,
  Android 17), et un court essai seulement avec Proton.
- Deux essais longs, sur ce Galaxy A10 : 12 h 45 avec la 0.5.5, puis 19 h avec
  le tunnel de la 0.6.0, en veille profonde forcée, téléphone branché, avec IVPN.
  Aucun redémarrage, et la sortie était celle du VPN à tous les contrôles, un
  toutes les 30 minutes : une coupure très brève a pu passer inaperçue. Après des
  coupures Wi-Fi de 3 à 15 s (0.5.5), le tunnel est revenu en 6 s environ.
- L'usure réelle de la batterie et le passage du Wi-Fi au réseau mobile n'ont
  pas été mesurés.
- Pas de ponts Tor (obfs4, Snowflake) : inutilisable là où Tor est bloqué.
- Pas de comptes de fournisseurs gérés par l'application, à la différence de
  Linux : il faut créer le `.conf` ou le QR code chez le fournisseur.
- Les configurations sont chiffrées par le Keystore du téléphone : elles ne se
  retrouvent pas sur un autre appareil.
- Le journal cite l'adresse du serveur.

## Licence

GPL-3.0. Les composants embarqués et leurs licences sont dans
[licences.txt](app/src/main/res/raw/licences.txt), et dans l'application :
Réglages → Licences. Projet indépendant, sans lien avec The Tor Project,
WireGuard ou un fournisseur VPN. Les logos de Proton VPN, Mullvad et IVPN sont
des marques de leurs propriétaires ; ils indiquent seulement le VPN utilisé.
