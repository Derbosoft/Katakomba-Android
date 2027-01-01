#!/usr/bin/env bash
# Cherche des fuites sur un émulateur (image AOSP, adb root), application
# installée et configurée.  Un générateur émet sans arrêt vers des adresses
# témoins ; tcpdump écoute les interfaces physiques.
#
#   outils/fuites.sh [tor]     durée : environ une minute
# « tor » : essaie Tor seul, sans VPN ; « Tor » doit être choisi dans l'application.
set -euo pipefail
cd "$(dirname "$0")/.."
. outils/env.sh
APP=org.katakomba.android
MODE=${1:-vpn}
INTERFACES='wlan0 eth0 radio0'      # radio0 : réseau mobile avant Android 10
adb root >/dev/null; adb wait-for-device
mkdir -p .cache

cat > .cache/generateur.sh <<'G'
# Compte shell (2000) : soumis au VPN comme n'importe quelle application.
i=0
while :; do
  i=$((i+1))
  echo x | nc -w 1 1.1.1.1 80 >/dev/null 2>&1 &
  # timeout : ce nc tourne sans fin si le port est annoncé injoignable.
  echo x | timeout 1 nc -u -w 1 9.9.9.9 4433 >/dev/null 2>&1 &
  ping -c 1 -W 1 8.8.8.8 >/dev/null 2>&1 &
  ping -c 1 -W 1 fuite$i.example.com >/dev/null 2>&1 &
  ping6 -c 1 -W 1 2606:4700:4700::1111 >/dev/null 2>&1 &
  sleep 0.5
done
G
# Pour les bascules : une fuite de quelques ms passerait entre deux salves.
# Un datagramme par ms, d'un programme compilé (voir debit.c).
if [ outils/debit.c -nt .cache/debit ]; then
  "$ANDROID_NDK_ROOT"/toolchains/llvm/prebuilt/linux-x86_64/bin/x86_64-linux-android26-clang \
    -O1 -static -o .cache/debit outils/debit.c
fi
adb push .cache/generateur.sh .cache/debit /data/local/tmp/ >/dev/null
adb shell chmod 755 /data/local/tmp/debit
TEMOINS='host 1.1.1.1 or host 8.8.4.4 or host 8.8.8.8 or host 9.9.9.9 or host 2606:4700:4700::1111 or port 53 or port 853'

capture() { adb shell "pkill tcpdump; for i in $INTERFACES; do tcpdump -i \$i -n -U -w /data/local/tmp/$1-\$i.pcap >/dev/null 2>&1 & done; sleep 1"; }
fin_capture() { adb shell 'pkill -INT tcpdump; sleep 1' || true; }
# Une fuite est une émission nouvelle : ping, datagramme, ouverture TCP (SYN)
# partant du téléphone.  Le reste (réponses en vol, fin d'une connexion ouverte
# avant le VPN) est compté à part, et affiché.
# Selon la version, l'émulateur est en 10.0.2.x ou 192.168.232.x : c'est la
# destination qui compte, d'où que parte le paquet.
VERS="dst host 1.1.1.1 or dst host 8.8.4.4 or dst host 8.8.8.8 or dst host 9.9.9.9 or dst host 2606:4700:4700::1111 or dst port 53 or dst port 853"
# Écarté : netd (Android) qui essaie le « DNS privé » du réseau, sans aucun nom.
NOUVEAU="($VERS) and not (dst host 10.0.2.3 and tcp dst port 853) and (icmp or icmp6 or udp or tcp[tcpflags] & (tcp-syn|tcp-ack) == tcp-syn)"
compter() { # phase [filtre en plus]
  for i in $INTERFACES; do
    adb shell "tcpdump -n -r /data/local/tmp/$1-$i.pcap '($TEMOINS)${2:+ and ($2)}' 2>/dev/null" || true   # interface absente de certaines versions
  done
}
toucher() { # expression sur le texte ou la description
  local p
  adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
  p=$(adb shell cat /sdcard/u.xml | tr '>' '\n' | grep -E "(text|content-desc)=\"($1)\"" | sed -n "${2:-1}p" \
    | grep -oP 'bounds="\[\K\d+,\d+\]\[\d+,\d+' | tr '][,' '   ' | awk '{print int(($1+$3)/2), int(($2+$4)/2)}') || true
  [ -n "$p" ] || { echo "introuvable à l'écran : $1" >&2; return 1; }
  # shellcheck disable=SC2086  # deux nombres
  adb shell input tap $p
}
bouton() { adb shell am start -W -f 0x10008000 -n $APP/.MainActivity >/dev/null; sleep 1; toucher 'Home|Connexion'; sleep 1
  toucher 'Connect|Connecter|Disconnect|Déconnecter'; }
en_marche() { adb shell "pidof libTor.so || pgrep -x libTor.so" >/dev/null; }   # pgrep : programme ARM traduit
poignee() {
  if [ "$MODE" = tor ]; then adb shell "su 2000 sh -c \"(printf 'GET / HTTP/1.0\r\n\r\n'; sleep 2) | nc -w 5 1.0.0.1 80\"" 2>/dev/null | grep -q HTTP
  else adb shell "ping -c 1 -W 2 10.64.0.1" >/dev/null 2>&1; fi
}

# Ouverte, l'application reprend seule un tunnel interrompu : le faire avant.
adb shell am start -W -n $APP/.MainActivity >/dev/null; sleep 3
if en_marche; then bouton; sleep 3; fi
adb shell 'su 2000 sh /data/local/tmp/generateur.sh >/dev/null 2>&1 &' 
trap 'adb shell "pkill -f generateur.sh; pkill debit; pkill tcpdump" || true' EXIT

capture temoin; sleep 5; fin_capture
n=$(compter temoin "$NOUVEAU" | wc -l)
echo "témoin, sans VPN : $n paquets vus (doit être > 0)"
[ "$n" -gt 0 ] || exit 1

bouton
until adb shell ip link show tun0 >/dev/null 2>&1; do sleep 0.1; done
sleep 1                               # réponses encore en vol
capture demarrage                     # Tor démarre, tunnel pas encore établi
for _ in $(seq 40); do poignee && break; sleep 1; done
fin_capture
capture etabli; sleep 8; fin_capture
phases="demarrage etabli bascule tormort"
if [ "$MODE" = tor ]; then
  phases="demarrage etabli portemorte tormort"
  capture portemorte
  adb shell 'su 2000 /data/local/tmp/debit 60 >/dev/null 2>&1 &'
  for _ in 1 2 3; do adb shell pkill -9 libportetor.so || true; sleep 3; done
  adb shell pkill debit || true
  fin_capture
else
  # Changement de serveur, aller et retour.  Le tun ne doit jamais être rouvert,
  # même entre deux fournisseurs : Android laisserait passer 15 ms en clair.
  toucher 'Servers|Serveurs'; sleep 1
  capture bascule
  adb shell 'su 2000 /data/local/tmp/debit 60 >/dev/null 2>&1 &'
  for _ in 1 2 3; do toucher 'se-got-wg-001'; sleep 1; toucher 'Onion'; sleep 1; done
  adb shell pkill debit || true
  for _ in $(seq 20); do poignee && break; sleep 1; done
  fin_capture
fi
capture tormort; adb shell pkill -9 libTor.so; sleep 8; fin_capture
echo "Tor relancé par l'application : $(en_marche && echo oui || echo non)"

echec=0
for p in $phases; do
  n=$(compter "$p" "$NOUVEAU" | tee ".cache/fuites${ANDROID_SERIAL:-}-$p.txt" | wc -l)
  tout=$(compter "$p" | tee ".cache/restes${ANDROID_SERIAL:-}-$p.txt" | wc -l)
  echo "$p : $n émissions hors du tunnel (doit être 0) ; restes d'avant le VPN : $((tout - n))"
  [ "$n" -eq 0 ] || { echec=1; head -5 ".cache/fuites${ANDROID_SERIAL:-}-$p.txt"; }
done
echo "autres destinations jointes en clair, tunnel établi :"
for i in $INTERFACES; do adb shell "tcpdump -n -q -r /data/local/tmp/etabli-$i.pcap 2>/dev/null" || true; done \
  | grep -oE '> [0-9a-f.:]+' | sort | uniq -c | sort -rn | head -8
exit $echec
