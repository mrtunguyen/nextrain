package app.prochaintrain.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arr(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

internal fun JsonObject.str(key: String): String? {
    val p = this[key] as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return p.content.takeIf { it.isNotBlank() }
}

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

internal fun parseRoot(json: String): JsonObject? =
    runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()

/**
 * Reads responses of Navitia-based APIs. Both the SNCF API and the Île-de-France Mobilités
 * journey planner speak this format (https://doc.navitia.io).
 */
object NavitiaParser {
    private val FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    /** Navitia date-times are local to the coverage, i.e. Paris time, with no offset. */
    fun parseTime(value: String?): Long? = value?.let {
        runCatching { LocalDateTime.parse(it, FORMAT).atZone(PARIS).toInstant().toEpochMilli() }.getOrNull()
    }

    fun parsePlaces(json: String): List<Station> {
        val root = parseRoot(json) ?: return emptyList()
        return root.arr("places")
            .filter { it.str("embedded_type") == "stop_area" }
            .mapNotNull { place ->
                val id = place.str("id") ?: return@mapNotNull null
                val name = place.str("name") ?: place.obj("stop_area")?.str("name") ?: return@mapNotNull null
                Station(id, name)
            }
    }

    private data class Disruption(val effect: String?, val message: String?)

    /**
     * One [Departure] per journey, described by its first public-transport leg.
     * Asked with data_freshness=realtime, times include delays and cancelled trains are absent.
     * Asked with data_freshness=base_schedule, times are the timetable and cancelled trains are
     * present with a NO_SERVICE status.
     */
    fun parseJourneys(json: String): List<Departure> {
        val root = parseRoot(json) ?: return emptyList()
        val disruptions = root.arr("disruptions").mapNotNull { d ->
            val id = d.str("id") ?: return@mapNotNull null
            val message = d.arr("messages").firstNotNullOfOrNull { it.str("text") }
                ?: d.str("cause")
                ?: d.arr("impacted_objects").flatMap { it.arr("impacted_stops") }
                    .firstNotNullOfOrNull { it.str("cause") }
            id to Disruption(d.obj("severity")?.str("effect"), message?.let(::cleanText))
        }.toMap()

        return root.arr("journeys").mapNotNull { journey ->
            val legs = journey.arr("sections").filter { it.str("type") == "public_transport" }
            val first = legs.firstOrNull() ?: return@mapNotNull null
            val info = first.obj("display_informations") ?: JsonObject(emptyMap())
            val time = parseTime(first.str("departure_date_time")) ?: return@mapNotNull null
            val baseTime = parseTime(first.str("base_departure_date_time")) ?: time
            val linked = info.arr("links")
                .filter { it.str("type") == "disruption" }
                .mapNotNull { disruptions[it.str("id")] }
            val lineId = first.arr("links").firstOrNull { it.str("type") == "line" }?.str("id")
            val headsign = info.str("trip_short_name") ?: info.str("headsign") ?: ""
            Departure(
                key = "${lineId.orEmpty()}|$headsign|$baseTime",
                baseTime = baseTime,
                time = time,
                arrival = parseTime(legs.last().str("arrival_date_time")),
                mode = info.str("commercial_mode") ?: info.str("physical_mode") ?: "",
                line = info.str("code") ?: "",
                lineId = lineId,
                headsign = headsign,
                direction = info.str("direction") ?: "",
                color = info.str("color"),
                textColor = info.str("text_color"),
                stopRef = first.obj("from")?.obj("stop_point")?.str("id") ?: first.obj("from")?.str("id"),
                transfers = journey.int("nb_transfers") ?: (legs.size - 1),
                cancelled = journey.str("status") == "NO_SERVICE" || linked.any { it.effect == "NO_SERVICE" },
                cause = linked.firstNotNullOfOrNull { it.message },
            )
        }
    }

    /**
     * Combines the two views of the timetable: running trains with their real times, plus the
     * scheduled trains that have been cancelled (which the realtime answer silently drops).
     */
    fun merge(realtime: List<Departure>, base: List<Departure>, now: Long, limit: Int = 6): List<Departure> {
        val running = realtime.filterNot { it.cancelled }
        val runningKeys = running.map { it.key }.toSet()
        val horizon = running.maxOfOrNull { it.baseTime } ?: Long.MAX_VALUE
        val causes = base.filter { it.cause != null }.associate { it.key to it.cause }
        val cancelled = base.filter { it.cancelled && it.key !in runningKeys && it.baseTime <= horizon }
        return (running.map { if (it.cause == null) it.copy(cause = causes[it.key]) else it } + cancelled)
            .filter { it.goneAt > now - 30_000 }
            .distinctBy { it.key }
            .sortedBy { it.baseTime }
            .take(limit)
    }

    /** API error identifier, e.g. "no_solution" or "date_out_of_bounds", if the body carries one. */
    fun errorId(json: String): String? = parseRoot(json)?.obj("error")?.str("id")

    private fun cleanText(text: String): String =
        text.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(140)
}

/** SIRI wraps most strings as {"value": "x"} or [{"value": "x"}]; accept any of the shapes. */
internal fun JsonElement?.siriText(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> content.takeIf { it.isNotBlank() }
    is JsonObject -> this["value"].siriText()
    is JsonArray -> firstOrNull().siriText()
}
