# Katakomba pour Android

[English](README.md) · **[Télécharger l'APK](https://github.com/Derbosoft/Katakomba-Android/releases/latest/download/katakomba-android.apk)** · [Versions](https://github.com/Derbosoft/Katakomba-Android/releases)

Tout le trafic du téléphone passe par WireGuard **à travers Tor**, comme
[Katakomba](https://github.com/Derbosoft/Katakomba) sous Linux, sans root.

```
applications ─► tun ─► wireguard-go ─UDP─► pont (Rust) ─► Tor ─► serveur VPN ─► Internet
```

![Écrans de l'application](captures/ecrans.png)

- **Serveurs** : autant que voulu, importés d'un fichier `.conf`, d'un QR code
  filmé ou d'une image de QR code.
- **Serveur de secours** : passe au suivant après 45 s sans réponse.
- **Circuit Tor** : latence affichée, changement d'un appui, ou automatique si
  elle dépasse un seuil.
- **Réglages** : démarrage avec le téléphone, alerte de coupure, accès au réseau
  local, batterie ou anonymat, pays de sortie évités.
- Tuile dans les réglages rapides ; français et anglais.

**Reste un prototype** : essayé sur émulateur (GrapheneOS 17 et Android 16),
jamais encore sur un vrai téléphone. N'y confiez pas votre sécurité.

## Installer

Android 8 ou plus récent, puce ARM 64 bits.

1. Depuis le téléphone, ouvrir le lien « Télécharger l'APK » ci-dessus.
2. Ouvrir le fichier et accepter l'installation depuis cette source.
3. Importer le `.conf` ou le QR code WireGuard de son fournisseur (Proton,
   Mullvad, IVPN), puis appuyer sur le crâne.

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

| Pièce | Origine |
|---|---|
| Pont WireGuard → Tor | `pont/` de Katakomba, inchangé (sous-module `katakomba/`), OpenSSL lié dans le binaire |
| Tor | binaire Android officiel du Tor Project, somme SHA-256 figée |
| WireGuard | `wireguard-go` officiel (`com.wireguard.android:tunnel`) |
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
`Endpoint`, pour joindre son propre serveur udp-over-tcp.

## Blocage hors tunnel

- Le tun est ouvert avant Tor et fermé en dernier, seulement sur demande : si
  Tor, le pont ou WireGuard tombe, le trafic est perdu, pas découvert.
- Pas d'IPv6 dans le tunnel : Android le bloque alors entièrement.
- Le proxy et le contrôle de Tor sont des sockets Unix privées : aucune autre
  application ne peut s'en servir.
- Si Android tue l'application elle-même, elle se relance en une minute
  environ, téléphone éveillé. D'ici là, seul le réglage système « VPN
  permanent » + « Bloquer les connexions sans VPN » protège : à activer. Même
  avec lui, Android laisse sortir des requêtes DNS (mesuré sous Android 16),
  mais ni TCP, ni ping, ni IPv6.
- Changer pour un serveur **d'une autre adresse** (autre fournisseur ou autre
  clé), ou activer « Réseau local », oblige à rouvrir le tunnel. Android laisse
  alors passer le trafic en clair pendant 15 ms environ (83 paquets sur 26 000,
  6 changements). Avec « blocage total » : aucun. Entre serveurs de même adresse
  le tunnel n'est pas rouvert : aucun non plus. Le serveur de secours automatique
  ne rouvre jamais le tunnel sans le blocage total.
- Une connexion ouverte avant l'appui sur « Connecter » peut finir hors du
  tunnel.

## Essais sur émulateur

```bash
emulator -avd katakomba &
outils/banc/serveur.sh /un/dossier/prive   # faux fournisseur derrière un .onion
outils/fuites.sh                           # deux serveurs de même adresse : Onion et se-got-wg-001 ; capture sur les interfaces physiques
outils/reseaux.sh 2                        # Wi-Fi ↔ mobile, mode avion
```

Le banc traverse le vrai réseau Tor sans compte VPN. Son débit n'est pas celui
d'un vrai fournisseur : un service `.onion` compte six relais au lieu de trois.

## Limites connues

- Jamais lancé sur un vrai téléphone (arm64) ni avec un vrai compte VPN ;
  batterie et veille profonde non mesurées.
- Le journal n'existe qu'en français.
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
WireGuard ou un fournisseur VPN.
