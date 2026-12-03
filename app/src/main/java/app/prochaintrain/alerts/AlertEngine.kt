package app.prochaintrain.alerts

import app.prochaintrain.data.Board
import app.prochaintrain.data.Departure
import app.prochaintrain.data.Trip
import app.prochaintrain.data.parisTime
import kotlinx.serialization.Serializable
import kotlin.math.abs

/** What the traveller has already been told about one train. */
@Serializable
data class TrainAlertState(
    val baseTime: Long,
    val leave: Boolean = false,
    val delay: Int = 0,
    val cancelled: Boolean = false,
    val platform: String? = null,
)

@Serializable
data class TripAlertState(
    val trains: Map<String, TrainAlertState> = emptyMap(),
    /** ISO date (Paris) for which the traveller pressed "Done for today". */
    val mutedDay: String? = null,
)

sealed interface AlertEvent {
    val departure: Departure

    /** Time to head to the station: the train leaves in [minutes]. */
    data class Leave(override val departure: Departure, val minutes: Int) : AlertEvent

    /** The train is [minutes] late; 0 means it was late and is back on schedule. */
    data class Delayed(override val departure: Departure, val minutes: Int) : AlertEvent

    data class Cancelled(override val departure: Departure, val next: Departure?) : AlertEvent

    data class Platform(override val departure: Departure, val platform: String, val changed: Boolean) : AlertEvent
}

data class Evaluation(
    val events: List<AlertEvent>,
    val state: TripAlertState,
    /** When to look again, epoch millis, or null if nothing is pending. */
    val wakeAt: Long?,
)

/**
 * Decides what is worth a notification. Pure: given the latest departures and what was
 * already announced, returns the new announcements and the updated memory.
 */
object AlertEngine {
    /** Delays and platforms are only announced for trains leaving within this long. */
    const val HORIZON = 60 * 60_000L
    /** While a train is inside the horizon, departures are re-checked this often. */
    const val FAST_REFRESH = 5 * 60_000L
    /** A delay is announced from this many minutes, and again when it moves by as much. */
    const val DELAY_STEP = 3
    /** On frequent lines, one "time to leave" covers the trains that follow this closely. */
    const val LEAVE_SPACING = 10 * 60_000L
    /** Below this, the train can no longer be caught and announcing it is just noise. */
    private const val TOO_LATE = 2 * 60_000L
    private const val FORGET_AFTER = 6 * 3_600_000L

    fun evaluate(trip: Trip, board: Board?, state: TripAlertState, now: Long): Evaluation {
        val prefs = trip.alerts
        val kept = state.trains.filterValues { it.baseTime > now - FORGET_AFTER }
        val pruned = state.copy(trains = kept)
        val today = parisTime(now).toLocalDate().toString()
        if (board == null || !prefs.any || state.mutedDay == today) return Evaluation(emptyList(), pruned, null)

        val events = mutableListOf<AlertEvent>()
        val trains = kept.toMutableMap()
        var wakeAt: Long? = null
        fun wake(at: Long) { wakeAt = minOf(wakeAt ?: Long.MAX_VALUE, at) }

        val watched = board.departures.filter { prefs.covers(it.baseTime) && it.goneAt > now }
        var lastLeave: Long? = null
        for (dep in watched) {
            var seen = trains[dep.key] ?: TrainAlertState(dep.baseTime)
            val near = dep.baseTime - now <= HORIZON

            if (near) wake(now + FAST_REFRESH) else wake(dep.baseTime - HORIZON)

            if (prefs.delays && near) {
                if (dep.cancelled) {
                    if (!seen.cancelled) {
                        val next = board.departures.firstOrNull { !it.cancelled && it.time > dep.baseTime }
                        events += AlertEvent.Cancelled(dep, next)
                        seen = seen.copy(cancelled = true)
                    }
                } else {
                    val delay = dep.delayMinutes
                    val announce = if (delay >= DELAY_STEP) abs(delay - seen.delay) >= DELAY_STEP else seen.delay >= DELAY_STEP
                    if (announce) {
                        events += AlertEvent.Delayed(dep, if (delay >= DELAY_STEP) delay else 0)
                        seen = seen.copy(delay = if (delay >= DELAY_STEP) delay else 0)
                    }
                }
            }

            if (prefs.platform && near && !dep.cancelled && dep.platform != null && dep.platform != seen.platform) {
                events += AlertEvent.Platform(dep, dep.platform, changed = seen.platform != null)
                seen = seen.copy(platform = dep.platform)
            }

            if (prefs.leave && !dep.cancelled && !seen.leave) {
                val leaveAt = dep.time - prefs.leaveMinutes * 60_000L
                val covered = lastLeave?.let { dep.time - it <= LEAVE_SPACING } ?: false
                val tooLate = dep.time - now < minOf(TOO_LATE, prefs.leaveMinutes * 60_000L)
                when {
                    covered || (tooLate && now >= leaveAt) -> seen = seen.copy(leave = true)
                    now >= leaveAt - 30_000 -> {
                        val minutes = ((dep.time - now + 59_999) / 60_000L).toInt().coerceAtLeast(0)
                        events += AlertEvent.Leave(dep, minutes)
                        seen = seen.copy(leave = true)
                        lastLeave = dep.time
                    }
                    else -> wake(leaveAt)
                }
            }

            trains[dep.key] = seen
        }
        return Evaluation(events, pruned.copy(trains = trains), wakeAt)
    }
}
