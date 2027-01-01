# Katakomba for Android

[Français](README.fr.md) · **[Download the APK](https://github.com/Derbosoft/Katakomba-Android/releases/latest/download/katakomba-android.apk)** · [Releases](https://github.com/Derbosoft/Katakomba-Android/releases)

Sends all of the phone's traffic through WireGuard **inside Tor**, like
[Katakomba](https://github.com/Derbosoft/Katakomba) on Linux. No root.

```
apps ─► tun ─► wireguard-go ─UDP─► bridge (Rust) ─► Tor ─► VPN server ─► Internet
apps ─► tun ─► gate (Rust) ─TCP─► Tor ─► Internet                        no VPN
```

**No VPN? Tor alone works too.** Pick “Use Tor alone” on the first screen, and
add a VPN later if you get one. See [Tor alone](#tor-alone).

![App screens](captures/ecrans.png)

- **Path**: the way a packet goes, from the phone to the Internet, with your
  VPN's logo and protocol (WireGuard). Each step lights up in turn, and a dot
  passes when data flows.
- **Servers**: as many as you like, from a `.conf` file, a scanned QR code or a
  picture of one.
- **Backup server**: moves to the next one after 45 s without an answer.
- **Tor circuit**: latency shown, changed with one tap or automatically above a
  threshold.
- **Settings**: start with the phone, drop alerts, local network access, battery
  or anonymity, avoided exit countries. The “?” at the top explains them all.
- Quick settings tile. English and French.

**Still a prototype**: tested on emulators (Android 8 to 16, GrapheneOS 17), and
on very few real phones (Tor alone, then Proton, Mullvad and IVPN through Tor).
Do not rely on it for your safety.

## Install

Android 8 or later, 64-bit ARM.

1. On the phone, open the “Download the APK” link above.
2. Open the file and allow installation from this source.
3. Import your provider's WireGuard `.conf` or QR code (Proton, Mullvad, IVPN),
   or choose “Use Tor alone”, then tap the skull.

For updates, [Obtainium](https://github.com/ImranR98/Obtainium) can follow this
repository: add `https://github.com/Derbosoft/Katakomba-Android`.

SHA-256 fingerprint of the signing certificate, which
[AppVerifier](https://github.com/soupslurpr/AppVerifier) can check:

```
org.katakomba.android
23:F2:6C:04:A1:2F:16:3A:A2:68:E1:A1:6A:30:AD:54:2D:E0:4C:7D:A0:94:E9:07:01:1B:DF:3A:B8:71:4D:7A
```

**GrapheneOS**: keep the “Network” permission allowed. When it is removed, the
system tells the app that there is simply no network; Katakomba detects it, says
so, and keeps traffic blocked.

GrapheneOS also turns on “Block connections without VPN” by itself at the first
connection: once disconnected, the phone has no Internet at all. The home screen
says so and links to the setting.

## Tor alone

- Each app gets its own Tor circuit (Android 10 or later), so an exit relay
  cannot tell that they belong to the same phone.
- Site names are resolved by Tor, never by the phone. `.onion` addresses work in
  every app that accepts them. Rare DNS questions (MX, SRV, TXT…) go to Quad9,
  through Tor.
- Tor only carries TCP: UDP is refused. Most calls and online games won't work.
- Sites see a Tor exit: some block it or ask for a CAPTCHA. Without HTTPS, the
  exit relay can read what goes through.
- An app can still identify you by itself, for example when you are signed in.
  For anonymous browsing, use Tor Browser.
- Katakomba never falls back from a VPN to Tor alone without you.

## What is blocked, and what is not

- The tunnel interface opens before Tor and closes last, only when you ask. If
  Tor, the bridge or WireGuard dies, traffic is dropped, not exposed.
- IPv6 is blocked entirely.
- If Android kills the app itself, it restarts within about a minute. Until then
  only the system settings “Always-on VPN” and “Block connections without VPN”
  protect you: turn them on.
- Switching server, provider, or between a VPN and Tor alone never reopens the
  tunnel, so nothing gets out during the change (since 0.6.0). TCP and QUIC
  connections opened through the previous server are closed: a site never sees
  one of them move from one address to another. Other UDP exchanges carry on
  through the new server.
- Only turning “Local network” on or off still reopens it: Android lets traffic
  out for about 15 ms, unless “Block connections without VPN” is on.
- After you tap Connect, Android needs about 50 ms (up to 260 measured on a busy
  emulator) to steer traffic into the tunnel. A connection opened before that may
  finish outside it. Wait for “Protected”.

## Known limits

- Few real phones tried (arm64), on Wi-Fi only: Tor alone, Mullvad and IVPN
  through Tor on a Galaxy A10 (unofficial LineageOS 24, Android 17), and only a
  short run with Proton.
- Two long runs, on that Galaxy A10: 12 h 45 with 0.5.5, then 19 h with the
  tunnel of 0.6.0, in forced deep sleep, plugged in, with IVPN. No restart, and
  the exit was the VPN's at every check, one every 30 minutes: a very short cut
  could have gone unseen. After Wi-Fi cuts of 3 to 15 s (0.5.5), the tunnel came
  back within about 6 s.
- Real battery drain and Wi-Fi/mobile switching were not measured.
- No Tor bridges (obfs4, Snowflake): unusable where Tor is blocked.
- The log shows the server's address.

Build instructions, accepted `.conf` files and test tools are described in the
[French README](README.fr.md).

## License

GPL-3.0. Bundled components and their licenses are listed in
[licences.txt](app/src/main/res/raw/licences.txt) and in the app under
Settings → Licenses. Independent project, not affiliated with The Tor Project,
WireGuard or any VPN provider. The Proton VPN, Mullvad and IVPN logos are
trademarks of their owners, shown only to identify the VPN in use.
