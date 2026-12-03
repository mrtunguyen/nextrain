package app.prochaintrain.data

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Station clocks in France all run on Paris time, whatever the phone is set to. */
val PARIS: ZoneId = ZoneId.of("Europe/Paris")

fun parisTime(epochMillis: Long): ZonedDateTime = Instant.ofEpochMilli(epochMillis).atZone(PARIS)

@Serializable
enum class Provider { SNCF, IDFM }

@Serializable
data class Station(val id: String, val name: String) {
    /** "Lyon Part-Dieu (Lyon)" -> "Lyon Part-Dieu". */
    val shortName: String get() = name.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "").ifBlank { name }
}

/**
 * When the traveller usually makes this trip, and what to tell them about.
 * The window is matched against a train's scheduled departure time.
 */
@Serializable
data class AlertPrefs(
    val leave: Boolean = true,
    val leaveMinutes: Int = 10,
    val delays: Boolean = true,
    val platform: Boolean = true,
    /** ISO days of week, 1 = Monday. */
    val days: Set<Int> = setOf(1, 2, 3, 4, 5),
    val startMinute: Int = 7 * 60,
    val endMinute: Int = 9 * 60 + 30,
) {
    val any: Boolean get() = leave || delays || platform

    fun covers(epochMillis: Long): Boolean {
        val t = parisTime(epochMillis)
        if (t.dayOfWeek.value !in days) return false
        val minute = t.hour * 60 + t.minute
        return if (startMinute <= endMinute) minute in startMinute..endMinute
        else minute >= startMinute || minute <= endMinute
    }

    /** Minutes from [epochMillis] until the window next opens, 0 if it is open now, null if never. */
    fun minutesUntilOpen(epochMillis: Long): Int? {
        if (days.isEmpty()) return null
        if (covers(epochMillis)) return 0
        val now = parisTime(epochMillis)
        for (dayOffset in 0..7) {
            val start = now.toLocalDate().plusDays(dayOffset.toLong())
                .atStartOfDay(PARIS).plusMinutes(startMinute.toLong())
            if (start.dayOfWeek.value !in days) continue
            val wait = java.time.Duration.between(now, start).toMinutes()
            if (wait >= 0) return wait.toInt()
        }
        return null
    }
}

@Serializable
data class Trip(
    val id: String,
    val provider: Provider,
    val from: Station,
    val to: Station,
    val directOnly: Boolean = true,
    val alerts: AlertPrefs = AlertPrefs(),
) {
    val title: String get() = "${from.shortName} → ${to.shortName}"
}

@Serializable
data class Departure(
    /** Stable identity of this train across refreshes: line, train number and scheduled time. */
    val key: String,
    /** Scheduled departure, epoch millis. */
    val baseTime: Long,
    /** Expected departure, epoch millis. Equals [baseTime] when on time. */
    val time: Long,
    val arrival: Long? = null,
    /** Commercial name, e.g. "TGV INOUI", "TER", "RER". */
    val mode: String = "",
    /** Line code, e.g. "A", "C", "N". Often empty for long-distance trains. */
    val line: String = "",
    val lineId: String? = null,
    /** Train number or mission code, e.g. "6607", "ZEUS". */
    val headsign: String = "",
    val direction: String = "",
    val color: String? = null,
    val textColor: String? = null,
    /** Stop point the train leaves from; used to look up the platform. */
    val stopRef: String? = null,
    val transfers: Int = 0,
    val platform: String? = null,
    val cancelled: Boolean = false,
    val cause: String? = null,
) {
    val delayMinutes: Int get() = ((time - baseTime) / 60_000L).toInt()

    /** Moment after which this train is no longer worth showing. */
    val goneAt: Long get() = if (cancelled) baseTime else maxOf(time, baseTime)

    /** Short label for the coloured badge: "A", "TGV", "TER"... */
    val badge: String
        get() {
            if (line.isNotBlank() && line.length <= 4) return line
            val m = mode.uppercase()
            return when {
                "OUIGO" in m -> "OUIGO"
                "TGV" in m -> "TGV"
                "INTERCIT" in m -> "IC"
                "TER" in m -> "TER"
                "RER" in m -> "RER"
                m.isBlank() -> "•"
                else -> m.substringBefore(' ').take(5)
            }
        }

    /** "TGV INOUI 6607". */
    val label: String get() = listOf(mode, headsign).filter { it.isNotBlank() }.joinToString(" ")
}

@Serializable
enum class BoardError { NO_KEY, BAD_KEY, QUOTA, NETWORK, SERVER }

/** The latest known departures for one trip. On a failed refresh the old departures are kept. */
@Serializable
data class Board(
    val tripId: String,
    val fetchedAt: Long = 0,
    val departures: List<Departure> = emptyList(),
    val error: BoardError? = null,
) {
    fun upcoming(now: Long): List<Departure> = departures.filter { it.goneAt > now - 30_000 }
}
