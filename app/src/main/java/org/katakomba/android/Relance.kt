package org.katakomba.android

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.SystemClock

/**
 * Relance le tunnel si Android a tué l'application.  START_STICKY n'y suffit
 * pas : la mort du processus supprime le tun, Android délie aussitôt le
 * service VPN et oublie de le redémarrer (constaté sous Android 16).
 *
 * L'alarme ne réveille pas le téléphone : endormi, il n'émet presque rien, et
 * elle sonne dès son réveil.
 *
 * Reçoit aussi le démarrage du téléphone et la mise à jour de l'application.
 */
class Relance : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (TunnelService.actif) return
        val raison = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED ->
                if (Options.courantes.value.demarrage) "Démarrage du téléphone." else return
            Intent.ACTION_MY_PACKAGE_REPLACED ->
                if (voulu(c)) "Application mise à jour." else return
            else -> "Application tuée par Android : relance."
        }
        // Jamais d'écran d'autorisation depuis l'arrière-plan.
        if (Serveurs.courant() == null || VpnService.prepare(c) != null) return
        Etat.noter(raison)
        TunnelService.demarrer(c)
    }

    companion object {
        private const val PERIODE = 60_000L

        private fun memoire(c: Context) = c.getSharedPreferences("relance", Context.MODE_PRIVATE)
        private fun voulu(c: Context) = memoire(c).getBoolean("voulu", false)

        private fun alarme(c: Context) = PendingIntent.getBroadcast(
            c, 0, Intent(c, Relance::class.java), PendingIntent.FLAG_IMMUTABLE,
        )

        /** Tuée puis rouverte par l'utilisateur : sans attendre l'alarme. */
        fun reprendre(c: Context) {
            if (TunnelService.actif || !voulu(c)) return
            if (Serveurs.courant() == null || VpnService.prepare(c) != null) return
            Etat.noter("Reprise du tunnel.")
            TunnelService.demarrer(c)
        }

        fun armer(c: Context) {
            memoire(c).edit().putBoolean("voulu", true).apply()
            c.getSystemService(AlarmManager::class.java).setRepeating(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + PERIODE, PERIODE, alarme(c),
            )
        }

        fun desarmer(c: Context) {
            memoire(c).edit().putBoolean("voulu", false).apply()
            c.getSystemService(AlarmManager::class.java).cancel(alarme(c))
        }
    }
}
