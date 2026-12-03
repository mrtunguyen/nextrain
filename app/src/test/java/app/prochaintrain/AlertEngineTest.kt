package app.prochaintrain

import app.prochaintrain.alerts.AlertEngine
import app.prochaintrain.alerts.AlertEvent
import app.prochaintrain.alerts.TripAlertState
import app.prochaintrain.data.AlertPrefs
import app.prochaintrain.data.Board
import app.prochaintrain.data.Departure
import app.prochaintrain.data.Provider
import app.prochaintrain.data.Station
import app.prochaintrain.data.Trip
import app.prochaintrain.data.TripPicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class AlertEngineTest {
    // Friday 4 December 2026, Paris time.
    private fun at(hhmm: String, day: String = "2026-12-04"): Long =
        ZonedDateTime.parse("${day}T$hhmm:00+01:00").toInstant().toEpochMilli()

    private val prefs = AlertPrefs(leave = true, leaveMinutes = 10, delays = true, platform = true)
    private fun trip(alerts: AlertPrefs = prefs, id: String = "t") =
        Trip(id, Provider.SNCF, Station("a", "Paris Gare de Lyon"), Station("b", "Lyon Part-Dieu"), alerts = alerts)

    private fun dep(base: String, delay: Int = 0, cancelled: Boolean = false, platform: String? = null) = Departure(
        key = "line||$base", baseTime = at(base), time = at(base) + delay * 60_000L, cancelled = cancelled, platform = platform,
    )

    private fun board(vararg deps: Departure) = Board("t", fetchedAt = 1, departures = deps.toList())

    @Test
    fun `nothing to say about a train that is on time and far from leaving`() {
        val result = AlertEngine.evaluate(trip(), board(dep("08:12")), TripAlertState(), at("07:30"))
        assertTrue(result.events.isEmpty())
        // Next look: the fast refresh, sooner than the 08:02 "time to leave".
        assertEquals(at("07:30") + AlertEngine.FAST_REFRESH, result.wakeAt)
    }

    @Test
    fun `time to leave fires once, ten minutes ahead`() {
        val early = AlertEngine.evaluate(trip(), board(dep("08:12")), TripAlertState(), at("08:01"))
        assertTrue(early.events.isEmpty())
        assertEquals(at("08:02"), early.wakeAt)

        val due = AlertEngine.evaluate(trip(), board(dep("08:12")), early.state, at("08:02"))
        assertEquals(listOf(AlertEvent.Leave(dep("08:12"), 10)), due.events)

        val again = AlertEngine.evaluate(trip(), board(dep("08:12")), due.state, at("08:05"))
        assertTrue(again.events.isEmpty())
    }

    @Test
    fun `time to leave follows a delay`() {
        val quiet = trip(prefs.copy(delays = false))
        val late = board(dep("08:12", delay = 15))
        // 08:02 would be right for the timetable, but the train now leaves at 08:27.
        val early = AlertEngine.evaluate(quiet, late, TripAlertState(), at("08:02"))
        assertTrue(early.events.isEmpty())
        val due = AlertEngine.evaluate(quiet, late, early.state, at("08:17"))
        assertEquals(listOf<AlertEvent>(AlertEvent.Leave(dep("08:12", delay = 15), 10)), due.events)
    }

    @Test
    fun `a delay is announced once, then again only when it moves`() {
        var state = TripAlertState()
        fun step(delay: Int, now: String): List<AlertEvent> {
            val result = AlertEngine.evaluate(trip(prefs.copy(leave = false)), board(dep("08:12", delay)), state, at(now))
            state = result.state
            return result.events
        }
        assertEquals(listOf(AlertEvent.Delayed(dep("08:12", 5), 5)), step(5, "07:40"))
        assertTrue(step(5, "07:45").isEmpty())
        assertTrue(step(6, "07:50").isEmpty())
        assertEquals(listOf(AlertEvent.Delayed(dep("08:12", 12), 12)), step(12, "07:55"))
        // Back on schedule matters as much: the traveller may have slowed down.
        assertEquals(listOf(AlertEvent.Delayed(dep("08:12", 0), 0)), step(0, "08:00"))
        assertTrue(step(1, "08:01").isEmpty())
    }

    @Test
    fun `a cancellation names the next train`() {
        val cancelled = dep("08:12", cancelled = true)
        val next = dep("08:42")
        val result = AlertEngine.evaluate(trip(), board(cancelled, next), TripAlertState(), at("07:40"))
        assertEquals(listOf<AlertEvent>(AlertEvent.Cancelled(cancelled, next)), result.events)
        // No "time to leave" is planned for the cancelled train, only for the 08:42.
        val later = AlertEngine.evaluate(trip(), board(cancelled, next), result.state, at("08:02"))
        assertTrue(later.events.isEmpty())
    }

    @Test
    fun `platform is announced, and announced again if it changes`() {
        val first = AlertEngine.evaluate(trip(), board(dep("08:12", platform = "7")), TripAlertState(), at("07:50"))
        assertEquals(listOf<AlertEvent>(AlertEvent.Platform(dep("08:12", platform = "7"), "7", changed = false)), first.events)
        val same = AlertEngine.evaluate(trip(), board(dep("08:12", platform = "7")), first.state, at("07:55"))
        assertTrue(same.events.isEmpty())
        val moved = AlertEngine.evaluate(trip(), board(dep("08:12", platform = "9")), same.state, at("07:58"))
        assertEquals(listOf<AlertEvent>(AlertEvent.Platform(dep("08:12", platform = "9"), "9", changed = true)), moved.events)
    }

    @Test
    fun `trains outside the usual travel time are ignored`() {
        val evening = AlertEngine.evaluate(trip(), board(dep("18:12", delay = 20)), TripAlertState(), at("18:00"))
        assertTrue(evening.events.isEmpty())
        assertNull(evening.wakeAt)
        // Saturday morning: right time, wrong day.
        val saturday = Departure("k", at("08:12", "2026-12-05"), at("08:12", "2026-12-05") + 20 * 60_000L)
        val weekend = AlertEngine.evaluate(trip(), board(saturday), TripAlertState(), at("08:00", "2026-12-05"))
        assertTrue(weekend.events.isEmpty())
    }

    @Test
    fun `done for today silences the rest of the day only`() {
        val muted = TripAlertState(mutedDay = "2026-12-04")
        val today = AlertEngine.evaluate(trip(), board(dep("08:12", delay = 20)), muted, at("08:00"))
        assertTrue(today.events.isEmpty())
        val monday = Departure("k", at("08:12", "2026-12-07"), at("08:12", "2026-12-07") + 20 * 60_000L)
        val nextDay = AlertEngine.evaluate(trip(), board(monday), muted, at("08:00", "2026-12-07"))
        assertFalse(nextDay.events.isEmpty())
    }

    @Test
    fun `on a frequent line one time-to-leave covers the trains right behind`() {
        val deps = arrayOf(dep("08:12"), dep("08:15"), dep("08:18"), dep("08:30"))
        val first = AlertEngine.evaluate(trip(), board(*deps), TripAlertState(), at("08:02"))
        assertEquals(1, first.events.count { it is AlertEvent.Leave })
        // 08:15 and 08:18 are covered; 08:30 gets its own alert at 08:20.
        val quiet = AlertEngine.evaluate(trip(), board(*deps), first.state, at("08:08"))
        assertTrue(quiet.events.isEmpty())
        val later = AlertEngine.evaluate(trip(), board(*deps), quiet.state, at("08:20"))
        assertEquals(listOf<AlertEvent>(AlertEvent.Leave(dep("08:30"), 10)), later.events)
    }

    @Test
    fun `a train that can no longer be caught is not announced`() {
        val result = AlertEngine.evaluate(trip(), board(dep("08:12")), TripAlertState(), at("08:11"))
        assertTrue(result.events.none { it is AlertEvent.Leave })
    }

    @Test
    fun `the usual travel window handles days and midnight`() {
        assertTrue(prefs.covers(at("07:00")))
        assertTrue(prefs.covers(at("09:30")))
        assertFalse(prefs.covers(at("09:31")))
        assertFalse(prefs.covers(at("08:00", "2026-12-06"))) // Sunday
        val night = AlertPrefs(days = setOf(5), startMinute = 23 * 60, endMinute = 30)
        assertTrue(night.covers(at("23:30")))
        assertFalse(night.covers(at("22:59")))
        assertEquals(0, prefs.minutesUntilOpen(at("08:00")))
        assertEquals(60, prefs.minutesUntilOpen(at("06:00")))
        // Friday 10:00 -> Monday 07:00.
        assertEquals(69 * 60, prefs.minutesUntilOpen(at("10:00")))
    }

    @Test
    fun `the widget shows the trip whose usual time is now or next`() {
        val morning = trip(id = "in")
        val evening = trip(prefs.copy(startMinute = 17 * 60, endMinute = 19 * 60), id = "out")
        val trips = listOf(morning, evening)
        assertEquals("in", TripPicker.pick(trips, null, at("08:00"))?.id)
        assertEquals("out", TripPicker.pick(trips, null, at("12:00"))?.id)
        assertEquals("out", TripPicker.pick(trips, null, at("18:00"))?.id)
        assertEquals("in", TripPicker.pick(trips, null, at("20:00"))?.id)
        // A pin wins over the automatic choice; tapping again returns to automatic.
        assertEquals("out", TripPicker.pick(trips, "out", at("08:00"))?.id)
        assertEquals("out", TripPicker.cycle(trips, null, at("08:00")))
        assertNull(TripPicker.cycle(trips, "out", at("08:00")))
        assertNull(TripPicker.cycle(listOf(morning), null, at("08:00")))
        assertNull(TripPicker.pick(emptyList(), null, at("08:00")))
    }
}
