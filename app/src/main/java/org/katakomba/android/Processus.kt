package org.katakomba.android

import java.util.concurrent.TimeUnit

/** Arrête un processus fils et attend sa fin, sans jamais bloquer : s'il
 *  ignore la demande polie, il est tué. */
fun Process.finir() {
    destroy()
    if (waitFor(3, TimeUnit.SECONDS)) return
    destroyForcibly()
    waitFor(2, TimeUnit.SECONDS)
}
