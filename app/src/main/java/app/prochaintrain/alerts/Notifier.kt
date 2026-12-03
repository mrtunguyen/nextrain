package app.prochaintrain.alerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.prochaintrain.R
import app.prochaintrain.data.Departure
import app.prochaintrain.data.Store
import app.prochaintrain.data.Trip
import app.prochaintrain.data.parisTime
import app.prochaintrain.ui.MainActivity
import app.prochaintrain.work.Scheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter

private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

fun clock(epochMillis: Long): String = parisTime(epochMillis).format(CLOCK)

object Notifier {
    private const val LEAVE = "leave"
    private const val DISRUPTION = "disruption"
    private const val PLATFORM = "platform"

    // One notification per trip and kind: a newer one replaces the older.
    private const val ID_LEAVE = 1
    private const val ID_DISRUPTION = 2
    private const val ID_PLATFORM = 3

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(LEAVE, context.getString(R.string.channel_leave), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(DISRUPTION, context.getString(R.string.channel_disruption), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(PLATFORM, context.getString(R.string.channel_platform), NotificationManager.IMPORTANCE_DEFAULT),
            )
        )
    }

    fun enabled(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    fun post(context: Context, trip: Trip, event: AlertEvent, now: Long) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        val dep = event.departure
        val time = clock(dep.baseTime)
        val to = trip.to.shortName
        val channel: String
        val id: Int
        val title: String
        var text: String? = null

        when (event) {
            is AlertEvent.Leave -> {
                channel = LEAVE
                id = ID_LEAVE
                title = context.getString(R.string.notif_leave_title, clock(dep.time), to)
                text = listOfNotNull(
                    context.resources.getQuantityString(R.plurals.notif_leave_text, event.minutes, describe(dep), event.minutes),
                    dep.platform?.let { context.getString(R.string.platform, it) },
                ).joinToString(" · ")
            }
            is AlertEvent.Delayed -> {
                channel = DISRUPTION
                id = ID_DISRUPTION
                if (event.minutes > 0) {
                    title = context.getString(R.string.notif_delay_title, time, to, event.minutes)
                    text = listOfNotNull(context.getString(R.string.notif_delay_text, clock(dep.time)), dep.cause)
                        .joinToString(" · ")
                } else {
                    title = context.getString(R.string.notif_ontime_title, time, to)
                }
            }
            is AlertEvent.Cancelled -> {
                channel = DISRUPTION
                id = ID_DISRUPTION
                title = context.getString(R.string.notif_cancel_title, time, to)
                text = listOfNotNull(
                    event.next?.let { context.getString(R.string.notif_cancel_next, clock(it.time)) }
                        ?: context.getString(R.string.notif_cancel_none),
                    dep.cause,
                ).joinToString(" · ")
            }
            is AlertEvent.Platform -> {
                channel = PLATFORM
                id = ID_PLATFORM
                title = context.getString(
                    if (event.changed) R.string.notif_platform_changed_title else R.string.notif_platform_title,
                    event.platform, clock(dep.time), to,
                )
                text = describe(dep)
            }
        }

        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val mute = PendingIntent.getBroadcast(
            context, trip.id.hashCode(),
            Intent(context, MuteReceiver::class.java).putExtra(MuteReceiver.TRIP_ID, trip.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_train)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSubText(trip.title)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(if (event is AlertEvent.Leave) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
            // Stale once the train has gone.
            .setTimeoutAfter((dep.goneAt - now).coerceAtLeast(0) + 5 * 60_000L)
            .addAction(0, context.getString(R.string.action_done_today), mute)
        if (event is AlertEvent.Leave) {
            // A live countdown to departure in the notification itself.
            builder.setWhen(dep.time).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
        }
        manager.notify(trip.id, id, builder.build())
    }

    fun cancel(context: Context, tripId: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        listOf(ID_LEAVE, ID_DISRUPTION, ID_PLATFORM).forEach { manager.cancel(tripId, it) }
    }

    private fun describe(dep: Departure): String = dep.label.ifBlank { dep.badge }
}

/** "Done for today": no more alerts for this trip until tomorrow. */
class MuteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val tripId = intent.getStringExtra(TRIP_ID) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val today = parisTime(System.currentTimeMillis()).toLocalDate().toString()
                Store(context).muteTrip(tripId, today)
                Notifier.cancel(context, tripId)
                Scheduler.refreshNow(context)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val TRIP_ID = "trip_id"
    }
}
