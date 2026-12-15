package app.reelsaver

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        Settings.load(this)
        Library.load(this)
    }
}
