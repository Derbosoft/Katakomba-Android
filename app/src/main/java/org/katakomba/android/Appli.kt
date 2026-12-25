package org.katakomba.android

import android.app.Application

class Appli : Application() {
    override fun onCreate() {
        super.onCreate()
        Options.charger(this)
        Serveurs.charger(this)
    }
}
