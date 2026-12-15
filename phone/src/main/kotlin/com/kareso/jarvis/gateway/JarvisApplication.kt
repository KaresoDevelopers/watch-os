package com.kareso.jarvis.gateway

import android.app.Application
import com.google.firebase.FirebaseApp

class JarvisApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (FirebaseApp.initializeApp(this) != null) {
            AppCheckInstaller.install()
        }
    }
}
