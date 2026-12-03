package app.prochaintrain

import app.prochaintrain.data.Departure
import app.prochaintrain.data.SiriParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SiriParserTest {
    private fun at(iso: String): Long = Instant.parse(iso).toEpochMilli()

    private val body = """
        {"Siri": {"ServiceDelivery": {"ResponseTimestamp": "2026-12-04T07:01:00.000Z", "StopMonitoringDelivery": [{
          "Version": "2.0", "Status": "true",
          "MonitoredStopVisit": [
            {
              "RecordedAtTime": "2026-12-04T07:00:40.000Z",
              "MonitoringRef": {"value": "STIF:StopArea:SP:43135:"},
              "MonitoredVehicleJourney": {
                "LineRef": {"value": "STIF:Line::C01742:"},
                "DirectionName": [{"value": "Saint-Germain-en-Laye"}],
                "DestinationName": [{"value": "Saint-Germain-en-Laye"}],
                "JourneyNote": [{"value": "ZEUS"}],
                "TrainNumbers": {"TrainNumberRef": [{"value": "ZEUS57"}]},
                "MonitoredCall": {
                  "StopPointName": [{"value": "Châtelet les Halles"}],
                  "VehicleAtStop": false,
                  "AimedDepartureTime": "2026-12-04T07:12:00.000Z",
                  "ExpectedDepartureTime": "2026-12-04T07:16:00.000Z",
                  "DepartureStatus": "delayed",
                  "ArrivalPlatformName": {"value": "2"}
                }
              }
            },
            {
              "MonitoredVehicleJourney": {
                "LineRef": {"value": "STIF:Line::C01743:"},
                "MonitoredCall": {
                  "ExpectedDepartureTime": "2026-12-04T07:12:30.000Z",
                  "DepartureStatus": "onTime",
                  "ArrivalPlatformName": {"value": "4"}
                }
              }
            },
            {
              "MonitoredVehicleJourney": {
                "LineRef": {"value": "STIF:Line::C01742:"},
                "MonitoredCall": {
                  "AimedDepartureTime": "2026-12-04T07:27:00.000Z",
                  "ExpectedDepartureTime": "2026-12-04T07:27:00.000Z",
                  "DepartureStatus": "cancelled"
                }
              }
            }
          ]
        }]}}}
    """

    private fun dep(lineId: String, base: String, headsign: String = "") = Departure(
        key = "$lineId|$headsign|$base", baseTime = at(base), time = at(base), lineId = lineId, headsign = headsign,
    )

    @Test
    fun `visits are read with platform, times and status`() {
        val visits = SiriParser.parse(body)
        assertEquals(3, visits.size)
        assertEquals("C01742", visits[0].lineCode)
        assertEquals("ZEUS57", visits[0].trainNumber)
        assertEquals("2", visits[0].platform)
        assertEquals(at("2026-12-04T07:16:00Z"), visits[0].expected)
        assertTrue(visits[2].cancelled)
    }

    @Test
    fun `the platform goes to the train on the same line at the same scheduled time`() {
        val departures = listOf(
            dep("line:IDFM:C01742", "2026-12-04T07:12:00Z"),
            dep("line:IDFM:C01742", "2026-12-04T07:42:00Z"),
        )
        val updated = SiriParser.apply(departures, SiriParser.parse(body))
        assertEquals("2", updated[0].platform)
        assertEquals(4, updated[0].delayMinutes)
        assertNull(updated[1].platform)
        assertEquals(0, updated[1].delayMinutes)
    }

    @Test
    fun `another line at the same time does not lend its platform`() {
        val updated = SiriParser.apply(listOf(dep("line:IDFM:C09999", "2026-12-04T07:12:00Z")), SiriParser.parse(body))
        assertNull(updated[0].platform)
    }

    @Test
    fun `a cancellation announced by the live feed is taken`() {
        val updated = SiriParser.apply(listOf(dep("line:IDFM:C01742", "2026-12-04T07:27:00Z")), SiriParser.parse(body))
        assertTrue(updated[0].cancelled)
    }

    @Test
    fun `journey planner stops translate to live feed references`() {
        assertEquals("STIF:StopArea:SP:43135:", SiriParser.monitoringRef("stop_point:IDFM:monomodalStopPlace:43135"))
        assertEquals("STIF:StopPoint:Q:473921:", SiriParser.monitoringRef("stop_point:IDFM:473921"))
        assertNull(SiriParser.monitoringRef("stop_point:SNCF:87686006:Train"))
        assertNull(SiriParser.monitoringRef(null))
    }

    @Test
    fun `garbage in, nothing out`() {
        assertTrue(SiriParser.parse("").isEmpty())
        assertTrue(SiriParser.parse("""{"Siri": {}}""").isEmpty())
    }
}
