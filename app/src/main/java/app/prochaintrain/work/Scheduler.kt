package app.prochaintrain.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Keeps departures fresh: a refresh every 15 minutes (the shortest period Android allows for
 * background work), plus an alarm for the moments that cannot wait that long, such as
 * "time to leave" or the next train moving up on the widget.
 */
object Scheduler {
    fun ensurePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork("periodic-refresh", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun refreshNow(context: Context, all: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<RefreshWorker>()
            .setInputData(workDataOf(RefreshWorker.ALL to all))
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("refresh-now", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun canUseExactAlarms(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun setAlarm(context: Context, at: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (at == null) {
            alarms.cancel(intent)
            return
        }
        try {
            if (canUseExactAlarms(context)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                return
            }
        } catch (_: SecurityException) {
            // The permission was withdrawn between the check and the call: fall through.
        }
        // Without the exact-alarm permission Android may deliver this a few minutes late.
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
    }
}

class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Refresher.run(applicationContext, fetch = true, all = inputData.getBoolean(ALL, false))
        return Result.success()
    }

    companion object {
        const val ALL = "all"
    }
}

/** Fired at the time [Refresher] asked for. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                // Act on what is already known straight away, so a "time to leave" is never
                // held up by a slow network, then fetch fresh data.
                Refresher.run(context, fetch = false)
                Scheduler.refreshNow(context)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Alarms and schedules do not survive a reboot or an app update: put them back. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Scheduler.ensurePeriodic(context)
                Scheduler.refreshNow(context)
            }
        }
    }
}
