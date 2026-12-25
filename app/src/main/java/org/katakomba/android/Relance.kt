package org.katakomba.android

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * Relance le tunnel si Android a tué l'application.  START_STICKY n'y suffit
 * pas : la mort du processus supprime le tun, Android délie aussitôt le
 * service VPN et oublie de le redémarrer (constaté sous Android 16).
 *
 * L'alarme ne réveille pas le téléphone : endormi, il n'émet presque rien, et
 * elle sonne dès son réveil.
 */
class Relance : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (!TunnelService.actif) {
            Etat.noter("Application tuée par Android : relance.")
            TunnelService.demarrer(c)
        }
    }

    companion object {
        private const val PERIODE = 60_000L

        private fun alarme(c: Context) = PendingIntent.getBroadcast(
            c, 0, Intent(c, Relance::class.java), PendingIntent.FLAG_IMMUTABLE,
        )

        fun armer(c: Context) {
            c.getSystemService(AlarmManager::class.java).setRepeating(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + PERIODE, PERIODE, alarme(c),
            )
        }

        fun desarmer(c: Context) {
            c.getSystemService(AlarmManager::class.java).cancel(alarme(c))
        }
    }
}
