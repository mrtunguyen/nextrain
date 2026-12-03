package app.prochaintrain

import android.app.Application
import app.prochaintrain.alerts.Notifier
import app.prochaintrain.work.Scheduler

class TrainApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        Scheduler.ensurePeriodic(this)
    }
}
