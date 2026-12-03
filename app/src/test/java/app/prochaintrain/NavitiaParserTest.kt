package app.prochaintrain

import app.prochaintrain.data.NavitiaParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

/** Responses below follow the shapes documented at doc.navitia.io (journeys, places, real time). */
class NavitiaParserTest {
    private fun at(iso: String): Long = ZonedDateTime.parse(iso).toInstant().toEpochMilli()

    private fun journey(
        dep: String,
        base: String = dep,
        number: String,
        status: String = "",
        disruption: String? = null,
    ) = """
        {
          "status": "$status",
          "nb_transfers": 0,
          "departure_date_time": "$dep",
          "sections": [
            {"type": "street_network", "mode": "walking", "departure_date_time": "$dep"},
            {
              "type": "public_transport",
              "departure_date_time": "$dep",
              "base_departure_date_time": "$base",
              "arrival_date_time": "20261204T101000",
              "from": {"id": "stop_point:SNCF:87686006:Train", "stop_point": {"id": "stop_point:SNCF:87686006:Train", "name": "Paris Gare de Lyon"}},
              "display_informations": {
                "commercial_mode": "TGV INOUI", "physical_mode": "Train grande vitesse", "code": "",
                "headsign": "$number", "trip_short_name": "$number", "direction": "Lyon Part-Dieu (Lyon)",
                "color": "000000", "text_color": "",
                "links": [${disruption?.let { """{"type": "disruption", "id": "$it", "rel": "disruptions", "internal": true}""" } ?: ""}]
              },
              "links": [
                {"type": "vehicle_journey", "id": "vehicle_journey:SNCF:2026-12-04:$number"},
                {"type": "line", "id": "line:SNCF:FR:Line::TGV1:"}
              ]
            }
          ]
        }
    """

    private fun response(journeys: List<String>, disruptions: String = "") =
        """{"journeys": [${journeys.joinToString(",")}], "disruptions": [$disruptions]}"""

    @Test
    fun `times are read as Paris time, in winter and in summer`() {
        assertEquals(at("2026-12-04T08:12:00+01:00"), NavitiaParser.parseTime("20261204T081200"))
        assertEquals(at("2026-07-04T08:12:00+02:00"), NavitiaParser.parseTime("20260704T081200"))
        assertNull(NavitiaParser.parseTime("not a date"))
    }

    @Test
    fun `a delayed train keeps its scheduled time and reports the delay`() {
        val delay = """{"id": "d1", "severity": {"effect": "SIGNIFICANT_DELAYS"}, "messages": [{"text": "<p>Panne d'un aiguillage</p>"}]}"""
        val deps = NavitiaParser.parseJourneys(
            response(listOf(journey("20261204T082200", "20261204T081200", "6607", "SIGNIFICANT_DELAYS", "d1")), delay)
        )
        assertEquals(1, deps.size)
        val dep = deps.single()
        assertEquals(at("2026-12-04T08:12:00+01:00"), dep.baseTime)
        assertEquals(at("2026-12-04T08:22:00+01:00"), dep.time)
        assertEquals(10, dep.delayMinutes)
        assertEquals("TGV INOUI 6607", dep.label)
        assertEquals("TGV", dep.badge)
        assertEquals("Panne d'un aiguillage", dep.cause)
        assertEquals("line:SNCF:FR:Line::TGV1:", dep.lineId)
        assertEquals("stop_point:SNCF:87686006:Train", dep.stopRef)
        assertFalse(dep.cancelled)
    }

    @Test
    fun `a cancelled train only exists in the timetable answer and is merged back in`() {
        val now = at("2026-12-04T08:00:00+01:00")
        val cancel = """{"id": "c1", "severity": {"effect": "NO_SERVICE", "name": "trip canceled"}, "messages": []}"""
        val base = NavitiaParser.parseJourneys(
            response(
                listOf(
                    journey("20261204T081200", number = "6607", status = "NO_SERVICE", disruption = "c1"),
                    journey("20261204T084200", number = "6609"),
                ),
                cancel,
            )
        )
        val realtime = NavitiaParser.parseJourneys(
            response(listOf(journey("20261204T084200", number = "6609"), journey("20261204T091200", number = "6611")))
        )
        val merged = NavitiaParser.merge(realtime, base, now)
        assertEquals(listOf("6607", "6609", "6611"), merged.map { it.headsign })
        assertTrue(merged[0].cancelled)
        assertFalse(merged[1].cancelled)
    }

    @Test
    fun `trains that already left are dropped`() {
        val now = at("2026-12-04T08:30:00+01:00")
        val realtime = NavitiaParser.parseJourneys(
            response(listOf(journey("20261204T081200", number = "6607"), journey("20261204T084200", number = "6609")))
        )
        assertEquals(listOf("6609"), NavitiaParser.merge(realtime, emptyList(), now).map { it.headsign })
    }

    @Test
    fun `an answer with no journeys gives an empty list`() {
        val body = """{"error": {"id": "no_solution", "message": "no solution found for this journey"}}"""
        assertTrue(NavitiaParser.parseJourneys(body).isEmpty())
        assertEquals("no_solution", NavitiaParser.errorId(body))
        assertTrue(NavitiaParser.parseJourneys("<html>gateway timeout</html>").isEmpty())
    }

    @Test
    fun `station search keeps stop areas only`() {
        val body = """
            {"places": [
              {"id": "admin:fr:69123", "name": "Lyon", "embedded_type": "administrative_region"},
              {"id": "stop_area:SNCF:87723197", "name": "Lyon Part-Dieu (Lyon)", "embedded_type": "stop_area",
               "stop_area": {"id": "stop_area:SNCF:87723197", "name": "Lyon Part-Dieu"}}
            ]}
        """
        val stations = NavitiaParser.parsePlaces(body)
        assertEquals(1, stations.size)
        assertEquals("stop_area:SNCF:87723197", stations[0].id)
        assertEquals("Lyon Part-Dieu", stations[0].shortName)
    }
}
