package app.nextrain

import android.app.Application
import app.nextrain.alerts.Notifier
import app.nextrain.work.Scheduler

class TrainApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        Scheduler.ensurePeriodic(this)
    }
}
