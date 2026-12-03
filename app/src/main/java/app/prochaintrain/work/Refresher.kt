package app.prochaintrain.work

import android.content.Context
import app.prochaintrain.alerts.AlertEngine
import app.prochaintrain.alerts.Notifier
import app.prochaintrain.alerts.TripAlertState
import app.prochaintrain.data.Board
import app.prochaintrain.data.Store
import app.prochaintrain.data.TrainRepository
import app.prochaintrain.data.Trip
import app.prochaintrain.widget.TrainWidget
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One pass of the app's background loop: fetch departures for the trips that matter right now,
 * send any notification that is due, redraw the widgets and book the next wake-up.
 */
object Refresher {
    /** A trip is fetched ahead of its usual travel time by this many minutes. */
    private const val LOOKAHEAD_MINUTES = 75
    private val mutex = Mutex()
    private val repository = TrainRepository()

    /**
     * @param fetch call the network; when false only the cached departures are re-evaluated.
     * @param all fetch every saved trip (the app is open) rather than only those in use.
     */
    suspend fun run(context: Context, fetch: Boolean, all: Boolean = false) = mutex.withLock {
        val app = context.applicationContext
        val store = Store(app)
        val now = System.currentTimeMillis()
        var snapshot = store.snapshot()
        if (snapshot.trips.isEmpty()) {
            Scheduler.setAlarm(app, null)
            TrainWidget.redrawAll(app)
            return@withLock
        }

        val shown = TrainWidget.shownTripIds(app, snapshot.trips, now)
        if (fetch) {
            val due = snapshot.trips.filter { all || it.id in shown || isWatched(it, snapshot.boards[it.id], now) }
            val boards = coroutineScope {
                due.map { trip ->
                    async { repository.fetchBoard(trip, snapshot.key(trip.provider), snapshot.boards[trip.id], now) }
                }.awaitAll()
            }
            store.saveBoards(boards)
            snapshot = store.snapshot()
        }

        var wakeAt: Long? = null
        fun wake(at: Long) { wakeAt = minOf(wakeAt ?: Long.MAX_VALUE, at) }

        val states = store.alertStates().filterKeys { id -> snapshot.trips.any { it.id == id } }.toMutableMap()
        for (trip in snapshot.trips) {
            val result = AlertEngine.evaluate(trip, snapshot.boards[trip.id], states[trip.id] ?: TripAlertState(), now)
            states[trip.id] = result.state
            result.events.forEach { Notifier.post(app, trip, it, now) }
            result.wakeAt?.let(::wake)
        }
        store.saveAlertStates(states)

        // Redraw when the train a widget shows has left, so the next one moves up.
        shown.mapNotNull { id -> snapshot.boards[id]?.upcoming(now)?.minOfOrNull { it.goneAt } }
            .minOrNull()?.let { wake(it + 15_000) }

        TrainWidget.redrawAll(app)
        Scheduler.setAlarm(app, wakeAt?.coerceAtLeast(now + 60_000))
    }

    /** True while the trip's alerts need fresh data: near its usual travel time, or a watched train has yet to leave. */
    private fun isWatched(trip: Trip, board: Board?, now: Long): Boolean {
        if (!trip.alerts.any) return false
        val opensIn = trip.alerts.minutesUntilOpen(now)
        if (opensIn != null && opensIn <= LOOKAHEAD_MINUTES) return true
        return board?.departures.orEmpty().any { trip.alerts.covers(it.baseTime) && it.goneAt > now }
    }
}
