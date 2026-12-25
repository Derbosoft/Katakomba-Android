#!/usr/bin/env bash
# Prépare les binaires natifs d'une architecture dans app/src/main/jniLibs :
#   libTor.so     Tor pour Android, binaire officiel du Tor Project (somme figée)
#   libpontwg.so  le pont WireGuard → Tor de Katakomba, compilé ici
# Ce sont des exécutables ; Android n'installe et ne laisse lancer que les
# fichiers nommés lib*.so.
#
#   outils/natif.sh {arm64-v8a|x86_64}
set -euo pipefail
cd "$(dirname "$0")/.."
. outils/env.sh

TOR_VERSION=16.0.4
API=26
case "${1:-}" in
  arm64-v8a) cible=aarch64-linux-android; arch=aarch64
             somme=b2f633359e1484912cd4edf5ea1290aebb0a9f3f1993f4efcf73cb8fe3e9b9b0 ;;
  x86_64)    cible=x86_64-linux-android; arch=x86_64
             somme=012130ae0cdc85ac53447e2b0b27741622a3472406e831ffebf4f4deab0b7e46 ;;
  *) echo "usage : $0 {arm64-v8a|x86_64}" >&2; exit 2 ;;
esac
sortie="app/src/main/jniLibs/$1"
mkdir -p "$sortie" .cache

archive=".cache/tor-expert-bundle-android-$arch-$TOR_VERSION.tar.gz"
[ -f "$archive" ] || curl -fsS --proto '=https' -o "$archive" \
  "https://archive.torproject.org/tor-package-archive/torbrowser/$TOR_VERSION/${archive#.cache/}"
echo "$somme  $archive" | sha256sum -c --quiet
tar xzOf "$archive" tor/libTor.so > "$sortie/libTor.so"
# Pays des relais, pour exclure des pays de sortie.
mkdir -p app/src/main/assets
tar xzOf "$archive" data/geoip > app/src/main/assets/geoip

llvm="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin"
export PATH="$llvm:$PATH"
c=${cible//-/_}; C=${c^^}
export "CC_$c=$llvm/$cible$API-clang" "AR_$c=$llvm/llvm-ar" "RANLIB_$c=$llvm/llvm-ranlib"
export "CARGO_TARGET_${C}_LINKER=$llvm/$cible$API-clang"
verrou=--locked; [ -f pont/Cargo.lock ] || verrou=
(cd pont && cargo build -q --release $verrou --target "$cible" --target-dir "target/$1")
cp "pont/target/$1/$cible/release/pont-wg" "$sortie/libpontwg.so"
chmod 755 "$sortie"/lib*.so
ls -l "$sortie"
