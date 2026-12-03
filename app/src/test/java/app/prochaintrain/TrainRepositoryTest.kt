package app.prochaintrain

import app.prochaintrain.data.Board
import app.prochaintrain.data.BoardError
import app.prochaintrain.data.Departure
import app.prochaintrain.data.Provider
import app.prochaintrain.data.Station
import app.prochaintrain.data.TrainRepository
import app.prochaintrain.data.Trip
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList

/** Drives the real HTTP client against a local server standing in for the two services. */
class TrainRepositoryTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private lateinit var repository: TrainRepository
    private var status = 200

    private val now = ZonedDateTime.parse("2026-12-04T08:00:00+01:00").toInstant().toEpochMilli()

    private fun journey(dep: String, base: String, number: String, line: String, stop: String, status: String = "") = """
        {"status": "$status", "nb_transfers": 0, "sections": [{
          "type": "public_transport", "departure_date_time": "$dep", "base_departure_date_time": "$base",
          "arrival_date_time": "20261204T101000",
          "from": {"stop_point": {"id": "$stop"}},
          "display_informations": {"commercial_mode": "RER", "code": "A", "headsign": "$number", "color": "E3051C", "links": []},
          "links": [{"type": "line", "id": "$line"}]
        }]}
    """

    private val line = "line:IDFM:C01742"
    private val stop = "stop_point:IDFM:monomodalStopPlace:43135"
    private val realtime = """{"journeys": [
        ${journey("20261204T081600", "20261204T081200", "ZEUS57", line, stop, "SIGNIFICANT_DELAYS")},
        ${journey("20261204T084200", "20261204T084200", "ZEUS59", line, stop)}
    ]}"""
    private val timetable = """{"journeys": [
        ${journey("20261204T080500", "20261204T080500", "ZEUS55", line, stop, "NO_SERVICE")},
        ${journey("20261204T081200", "20261204T081200", "ZEUS57", line, stop)}
    ]}"""
    private val liveFeed = """{"Siri": {"ServiceDelivery": {"StopMonitoringDelivery": [{"MonitoredStopVisit": [{
        "MonitoredVehicleJourney": {
          "LineRef": {"value": "STIF:Line::C01742:"},
          "TrainNumbers": {"TrainNumberRef": [{"value": "ZEUS57"}]},
          "MonitoredCall": {
            "AimedDepartureTime": "${Instant.ofEpochMilli(now + 12 * 60_000L)}",
            "ExpectedDepartureTime": "${Instant.ofEpochMilli(now + 17 * 60_000L)}",
            "DepartureStatus": "delayed", "ArrivalPlatformName": {"value": "2"}
          }
        }
    }]}]}}}"""
    private val places = """{"places": [{"id": "stop_area:IDFM:71264", "name": "Châtelet les Halles (Paris)", "embedded_type": "stop_area"}]}"""

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                if (status != 200) return MockResponse().setResponseCode(status)
                val url = request.requestUrl!!
                val body = when {
                    url.encodedPath.endsWith("/places") -> places
                    url.encodedPath.endsWith("/stop-monitoring") -> liveFeed
                    url.queryParameter("data_freshness") == "realtime" -> realtime
                    else -> timetable
                }
                return MockResponse().setBody(body)
            }
        }
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        repository = TrainRepository(OkHttpClient(), sncfBase = "$base/sncf", primBase = "$base/prim")
    }

    @After
    fun stop() = server.shutdown()

    private fun trip(provider: Provider, directOnly: Boolean = true) =
        Trip("t", provider, Station("stop_area:X:1", "A"), Station("stop_area:X:2", "B"), directOnly = directOnly)

    @Test
    fun `Paris-region board combines the planner, the timetable and the live feed`() = runBlocking {
        val board = repository.fetchBoard(trip(Provider.IDFM), "my-key", null, now)

        assertNull(board.error)
        assertEquals(now, board.fetchedAt)
        assertEquals(listOf("ZEUS55", "ZEUS57", "ZEUS59"), board.departures.map { it.headsign })
        val (cancelled, late, onTime) = board.departures
        assertTrue(cancelled.cancelled)
        // The live feed is fresher than the planner: +5 rather than +4, and it knows the platform.
        assertEquals(5, late.delayMinutes)
        assertEquals("2", late.platform)
        assertNull(onTime.platform)

        val planner = requests.filter { it.path!!.startsWith("/prim/v2/navitia/journeys") }
        assertEquals(setOf("realtime", "base_schedule"), planner.map { it.requestUrl!!.queryParameter("data_freshness") }.toSet())
        planner.forEach {
            assertEquals("my-key", it.getHeader("apikey"))
            assertEquals("stop_area:X:1", it.requestUrl!!.queryParameter("from"))
            assertEquals("stop_area:X:2", it.requestUrl!!.queryParameter("to"))
            assertEquals("0", it.requestUrl!!.queryParameter("max_nb_transfers"))
        }
        val feed = requests.single { it.path!!.startsWith("/prim/stop-monitoring") }
        assertEquals("STIF:StopArea:SP:43135:", feed.requestUrl!!.queryParameter("MonitoringRef"))
        assertEquals("my-key", feed.getHeader("apikey"))
    }

    @Test
    fun `SNCF board sends the key as Authorization and never calls the live feed`() = runBlocking {
        val board = repository.fetchBoard(trip(Provider.SNCF, directOnly = false), "sncf-key", null, now)

        assertNull(board.error)
        assertEquals(4, board.departures[1].delayMinutes)
        assertTrue(board.departures.all { it.platform == null })
        assertTrue(requests.all { it.path!!.startsWith("/sncf/journeys") })
        requests.forEach {
            assertEquals("sncf-key", it.getHeader("Authorization"))
            assertNull(it.requestUrl!!.queryParameter("max_nb_transfers"))
        }
    }

    @Test
    fun `a platform already announced survives a refresh that does not repeat it`() = runBlocking {
        val key = "line:IDFM:C01742|ZEUS59|${now + 42 * 60_000L}"
        val before = Board("t", now - 60_000, listOf(Departure(key, now + 42 * 60_000L, now + 42 * 60_000L, platform = "B")))
        val board = repository.fetchBoard(trip(Provider.IDFM), "my-key", before, now)
        assertEquals("B", board.departures.single { it.headsign == "ZEUS59" }.platform)
    }

    @Test
    fun `a rejected key is reported and the last known trains are kept`() = runBlocking {
        status = 401
        val before = Board("t", now - 60_000, listOf(Departure("k", now + 600_000, now + 600_000)))
        val board = repository.fetchBoard(trip(Provider.SNCF), "wrong", before, now)
        assertEquals(BoardError.BAD_KEY, board.error)
        assertEquals(before.departures, board.departures)
        assertEquals(before.fetchedAt, board.fetchedAt)
    }

    @Test
    fun `quota, outage and missing key each get their own error`() = runBlocking {
        status = 429
        assertEquals(BoardError.QUOTA, repository.fetchBoard(trip(Provider.SNCF), "k", null, now).error)
        status = 503
        assertEquals(BoardError.SERVER, repository.fetchBoard(trip(Provider.SNCF), "k", null, now).error)
        requests.clear()
        assertEquals(BoardError.NO_KEY, repository.fetchBoard(trip(Provider.SNCF), " ", null, now).error)
        assertTrue(requests.isEmpty())
        server.shutdown()
        assertEquals(BoardError.NETWORK, repository.fetchBoard(trip(Provider.SNCF), "k", null, now).error)
    }

    @Test
    fun `no train between the two stations is an empty board, not an error`() = runBlocking {
        status = 404
        val board = repository.fetchBoard(trip(Provider.SNCF), "k", null, now)
        assertNull(board.error)
        assertTrue(board.departures.isEmpty())
    }

    @Test
    fun `station search asks for stop areas only`() = runBlocking {
        val stations = repository.searchStations(Provider.IDFM, "my-key", "châtelet")
        assertEquals(listOf(Station("stop_area:IDFM:71264", "Châtelet les Halles (Paris)")), stations)
        val request = requests.single()
        assertEquals("/prim/v2/navitia/places", request.requestUrl!!.encodedPath)
        assertEquals("châtelet", request.requestUrl!!.queryParameter("q"))
        assertEquals("stop_area", request.requestUrl!!.queryParameter("type[]"))
    }
}
