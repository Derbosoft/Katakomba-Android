# Katakomba pour Android — prototype 0.1

Tout le trafic du téléphone passe par WireGuard **à travers Tor**, comme
[Katakomba](https://github.com/Derbosoft/Katakomba) sous Linux, sans root.

```
applications ─► tun ─► wireguard-go ─UDP─► pont (Rust) ─► Tor ─► serveur VPN ─► Internet
```

Prototype : un seul serveur, un bouton marche/arrêt. Il sert à répondre à une
question : la batterie et les changements de réseau restent-ils supportables ?

| Pièce | Origine |
|---|---|
| Pont WireGuard → Tor | `pont/` de Katakomba, inchangé (sous-module `katakomba/`), OpenSSL lié dans le binaire |
| Tor | binaire Android officiel du Tor Project, somme SHA-256 figée |
| WireGuard | `wireguard-go` officiel (`com.wireguard.android:tunnel`) |
| Service, écran | `app/`, Kotlin, sans autre dépendance |

## Construire

Outils attendus sous `~/Android` (voir `outils/env.sh`) : JDK 21, SDK 36,
NDK 29, Rust 1.100.1 avec les cibles `aarch64-linux-android` et
`x86_64-linux-android`.

```bash
git submodule update --init
outils/natif.sh arm64-v8a            # téléphones
outils/natif.sh x86_64               # émulateur
. outils/env.sh && ./gradlew testDebugUnitTest lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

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
- Une connexion ouverte avant l'appui sur « Connecter » peut finir hors du
  tunnel.

## Essais sur émulateur

```bash
emulator -avd katakomba &
outils/banc/serveur.sh /un/dossier/prive   # faux fournisseur derrière un .onion
outils/fuites.sh                           # capture sur les interfaces physiques
outils/reseaux.sh 2                        # Wi-Fi ↔ mobile, mode avion
```

Le banc traverse le vrai réseau Tor sans compte VPN. Son débit n'est pas celui
d'un vrai fournisseur : un service `.onion` compte six relais au lieu de trois.

## Limites connues

- Clé WireGuard dans le dossier privé de l'application, non chiffrée en plus.
- Pas de bascule entre serveurs, de comptes gérés ni de mesure du circuit.
- Le journal cite l'adresse du serveur.
