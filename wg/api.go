/* SPDX-License-Identifier: Apache-2.0
 *
 * Copyright © 2017-2022 Jason A. Donenfeld <Jason@zx2c4.com>. All Rights Reserved.
 * Copyright © 2026 Derbo : traduction d'adresses, interface réduite.
 */

// wireguard-go pour Katakomba, d'après libwg-go de wireguard-android.
package main

// #cgo LDFLAGS: -llog
// #include <android/log.h>
// #include <stdlib.h>
import "C"

import (
	"fmt"
	"runtime/debug"
	"strconv"
	"strings"
	"unsafe"

	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"

	"katakomba/wg/traduction"
)

// Un seul tunnel à la fois ; l'application n'appelle que depuis un fil unique.
var actuel *device.Device

var etiquette = C.CString("Katakomba/WireGuard")

func erreur(format string, args ...any) {
	s := C.CString(fmt.Sprintf(format, args...))
	C.__android_log_write(C.ANDROID_LOG_ERROR, etiquette, s)
	C.free(unsafe.Pointer(s))
}

// wgDemarrer devient propriétaire de `fd`, même en cas d'échec.
//
//export wgDemarrer
func wgDemarrer(fd int32, reglages, regles string) int32 {
	wgArreter()
	vrai, _, err := tun.CreateUnmonitoredTUNFromFD(int(fd))
	if err != nil {
		unix.Close(int(fd))
		erreur("tun : %v", err)
		return -1
	}
	traduit, err := traduction.Nouveau(vrai, regles)
	if err != nil {
		vrai.Close()
		erreur("%v", err)
		return -2
	}
	d := device.NewDevice(traduit, conn.NewStdNetBind(), &device.Logger{Verbosef: device.DiscardLogf, Errorf: erreur})
	if err = d.IpcSet(reglages); err == nil {
		d.DisableSomeRoamingForBrokenMobileSemantics()
		err = d.Up()
	}
	if err != nil {
		d.Close()
		erreur("démarrage : %v", err)
		return -3
	}
	actuel = d
	return 0
}

//export wgArreter
func wgArreter() {
	if actuel != nil {
		actuel.Close()
		actuel = nil
		// Sans quoi Go garde les tampons des tunnels passés : 250 Mo.
		debug.FreeOSMemory()
	}
}

// wgMesurer : dernière poignée de main (s), octets reçus, octets émis.  Le texte
// de wireguard-go contient la clé privée : il ne sort pas d'ici.
//
//export wgMesurer
func wgMesurer(sortie *int64) {
	mesure := unsafe.Slice(sortie, 3)
	if actuel == nil {
		return
	}
	texte, _ := actuel.IpcGet()
	for ligne := range strings.Lines(texte) {
		nom, valeur, _ := strings.Cut(strings.TrimSpace(ligne), "=")
		for i, voulu := range [3]string{"last_handshake_time_sec", "rx_bytes", "tx_bytes"} {
			if nom == voulu {
				mesure[i], _ = strconv.ParseInt(valeur, 10, 64)
			}
		}
	}
}

func main() {}
