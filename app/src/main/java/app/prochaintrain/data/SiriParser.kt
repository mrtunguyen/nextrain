package app.prochaintrain.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.abs

/** One train announced at a stop by the Île-de-France "next departures" feed. */
data class SiriVisit(
    val lineCode: String?,
    val trainNumber: String?,
    val aimed: Long?,
    val expected: Long?,
    val platform: String?,
    val cancelled: Boolean,
)

/**
 * Reads the Île-de-France Mobilités stop-monitoring feed (SIRI Lite). The journey planner
 * does not know platforms; this feed does, for the lines whose operator publishes them
 * (mainly SNCF Transilien and RER).
 */
object SiriParser {
    private val LINE_CODE = Regex("C\\d{4,}")

    /** "line:IDFM:C01742" and "STIF:Line::C01742:" both identify line C01742. */
    fun lineCode(ref: String?): String? = ref?.let { LINE_CODE.find(it)?.value }

    /**
     * The feed's name for a stop the journey planner knows.
     * Stations are published as stop areas, individual quays as stop points.
     */
    fun monitoringRef(stopPointId: String?): String? {
        val id = stopPointId ?: return null
        val number = id.substringAfterLast(':').takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null
        return when {
            !id.contains("IDFM") -> null
            id.contains("monomodalStopPlace") || id.startsWith("stop_area") -> "STIF:StopArea:SP:$number:"
            else -> "STIF:StopPoint:Q:$number:"
        }
    }

    fun parse(json: String): List<SiriVisit> {
        val delivery = parseRoot(json)?.obj("Siri")?.obj("ServiceDelivery") ?: return emptyList()
        return delivery.arr("StopMonitoringDelivery").flatMap { it.arr("MonitoredStopVisit") }.map { visit ->
            val journey = visit.obj("MonitoredVehicleJourney") ?: visit
            val call = journey.obj("MonitoredCall") ?: journey
            val status = (call["DepartureStatus"] ?: call["ArrivalStatus"]).siriText()
            val number = (journey.obj("TrainNumbers")?.get("TrainNumberRef") as? JsonArray)
                ?.firstOrNull().siriText()
                ?: journey["VehicleJourneyName"].siriText()
                ?: journey["JourneyNote"].siriText()
            SiriVisit(
                lineCode = lineCode(journey["LineRef"].siriText()),
                trainNumber = number,
                aimed = time(call, "AimedDepartureTime") ?: time(call, "AimedArrivalTime"),
                expected = time(call, "ExpectedDepartureTime") ?: time(call, "ExpectedArrivalTime"),
                platform = (call["DeparturePlatformName"] ?: call["ArrivalPlatformName"]).siriText(),
                cancelled = status.equals("cancelled", ignoreCase = true),
            )
        }
    }

    private fun time(call: JsonObject, key: String): Long? = call[key].siriText()?.let { text ->
        runCatching { Instant.parse(text).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }
            .getOrNull()
    }

    /**
     * Adds what the live feed knows to each departure: the platform, a fresher expected time,
     * a cancellation. A departure is only touched when a visit clearly is the same train.
     */
    fun apply(departures: List<Departure>, visits: List<SiriVisit>): List<Departure> {
        if (visits.isEmpty()) return departures
        return departures.map { dep ->
            val visit = match(dep, visits) ?: return@map dep
            val expected = visit.expected?.takeIf { abs(it - dep.baseTime) < 3 * 3_600_000L }
            dep.copy(
                platform = visit.platform ?: dep.platform,
                cancelled = dep.cancelled || visit.cancelled,
                time = if (visit.cancelled) dep.time else expected ?: dep.time,
            )
        }
    }

    private fun match(dep: Departure, visits: List<SiriVisit>): SiriVisit? {
        val line = lineCode(dep.lineId) ?: return null
        val sameLine = visits.filter { it.lineCode == line }
        val window = 90_000L
        // Same train number on the same line, close to the same time: certain.
        sameLine.firstOrNull { v ->
            dep.headsign.isNotBlank() && v.trainNumber.equals(dep.headsign, ignoreCase = true) &&
                listOfNotNull(v.aimed, v.expected).any { abs(it - dep.baseTime) < 2 * 3_600_000L }
        }?.let { return it }
        // Same scheduled time on the same line.
        sameLine.filter { it.aimed != null && abs(it.aimed - dep.baseTime) <= window }
            .minByOrNull { abs(it.aimed!! - dep.baseTime) }?.let { return it }
        // No schedule published: fall back to the expected time.
        return sameLine.filter { it.aimed == null && it.expected != null && abs(it.expected - dep.time) <= window }
            .minByOrNull { abs(it.expected!! - dep.time) }
    }
}
