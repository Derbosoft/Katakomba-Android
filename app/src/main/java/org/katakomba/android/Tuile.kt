package org.katakomba.android

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Tuile des réglages rapides : un appui, sans ouvrir l'application. */
class Tuile : TileService() {
    private var portee: CoroutineScope? = null

    override fun onStartListening() {
        portee = CoroutineScope(Dispatchers.Main + Job()).also { p ->
            p.launch { Etat.vue.map { it.phase }.distinctUntilChanged().collect(::montrer) }
        }
    }

    override fun onStopListening() {
        portee?.cancel()
        portee = null
    }

    private fun montrer(phase: Phase) {
        val t = qsTile ?: return
        t.state = if (phase == Phase.ARRETE) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        t.label = getString(R.string.app)
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = getString(TunnelService.libelle(phase))
        t.updateTile()
    }

    override fun onClick() {
        when {
            // Téléphone verrouillé : couper la protection demande le code.
            Etat.vue.value.phase != Phase.ARRETE -> unlockAndRun { TunnelService.arreter(this) }
            Serveurs.courant() != null && VpnService.prepare(this) == null -> TunnelService.demarrer(this)
            else -> ouvrir()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun ouvrir() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}
