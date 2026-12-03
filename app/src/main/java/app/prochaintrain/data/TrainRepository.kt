package app.prochaintrain.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiException(val error: BoardError, message: String) : Exception(message)

/**
 * Talks to the two open-data services:
 *  - SNCF (api.sncf.com): every SNCF train in France, a Navitia API.
 *  - Île-de-France Mobilités PRIM: the Paris-region journey planner (also Navitia) and the
 *    live "next departures" feed, which is the only source of platform numbers.
 */
class TrainRepository(
    private val client: OkHttpClient = defaultClient,
    private val sncfBase: String = SNCF,
    private val primBase: String = PRIM,
) {

    suspend fun searchStations(provider: Provider, key: String, query: String): List<Station> {
        val url = navitiaUrl(provider, "places").newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("type[]", "stop_area")
            .addQueryParameter("count", "12")
            .addQueryParameter("disable_geojson", "true")
            .build()
        return NavitiaParser.parsePlaces(get(provider, key, url))
    }

    /**
     * Next departures for [trip]. Never throws: on failure the previous departures are kept
     * and the error is recorded on the board.
     */
    suspend fun fetchBoard(trip: Trip, key: String, previous: Board?, now: Long): Board {
        val old = previous ?: Board(trip.id)
        if (key.isBlank()) return old.copy(error = BoardError.NO_KEY)
        return try {
            val (realtime, base) = coroutineScope {
                val live = async { journeys(trip, key, "realtime") }
                val timetable = async { runCatching { journeys(trip, key, "base_schedule") }.getOrDefault(emptyList()) }
                live.await() to timetable.await()
            }
            var departures = NavitiaParser.merge(realtime, base, now)
            // Platforms are not re-announced on every refresh: keep the ones already known.
            val knownPlatforms = old.departures.filter { it.platform != null }.associate { it.key to it.platform }
            departures = departures.map { it.copy(platform = knownPlatforms[it.key]) }
            if (trip.provider == Provider.IDFM) departures = withLiveFeed(departures, key, now)
            Board(trip.id, fetchedAt = now, departures = departures, error = null)
        } catch (e: ApiException) {
            old.copy(error = e.error)
        } catch (e: IOException) {
            old.copy(error = BoardError.NETWORK)
        }
    }

    private suspend fun journeys(trip: Trip, key: String, freshness: String): List<Departure> {
        val url = navitiaUrl(trip.provider, "journeys").newBuilder()
            .addQueryParameter("from", trip.from.id)
            .addQueryParameter("to", trip.to.id)
            .addQueryParameter("data_freshness", freshness)
            .addQueryParameter("count", "5")
            .addQueryParameter("direct_path", "none")
            .addQueryParameter("disable_geojson", "true")
            .apply { if (trip.directOnly) addQueryParameter("max_nb_transfers", "0") }
            .build()
        val body = get(trip.provider, key, url, emptyOn404 = true)
        return NavitiaParser.parseJourneys(body)
    }

    /** Asks the live feed about trains leaving soon; platforms appear roughly 20 minutes ahead. */
    private suspend fun withLiveFeed(departures: List<Departure>, key: String, now: Long): List<Departure> {
        val soon = departures.filter { !it.cancelled && it.time - now <= LIVE_FEED_HORIZON }
        val refs = soon.mapNotNull { SiriParser.monitoringRef(it.stopRef) }.distinct().take(2)
        var result = departures
        for (ref in refs) {
            val url = "$primBase/stop-monitoring".toHttpUrl().newBuilder()
                .addQueryParameter("MonitoringRef", ref)
                .build()
            val visits = runCatching { SiriParser.parse(get(Provider.IDFM, key, url, emptyOn404 = true)) }
                .getOrDefault(emptyList())
            result = SiriParser.apply(result, visits)
        }
        return result
    }

    private suspend fun get(provider: Provider, key: String, url: HttpUrl, emptyOn404: Boolean = false): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url)
                .header("Accept", "application/json")
                .header(if (provider == Provider.SNCF) "Authorization" else "apikey", key)
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> body
                    response.code == 401 || response.code == 403 ->
                        throw ApiException(BoardError.BAD_KEY, "HTTP ${response.code}")
                    response.code == 429 -> throw ApiException(BoardError.QUOTA, "HTTP 429")
                    // Navitia answers 404 with an error id when there is simply nothing to return.
                    response.code == 404 && emptyOn404 -> "{}"
                    else -> throw ApiException(BoardError.SERVER, "HTTP ${response.code}")
                }
            }
        }

    private fun navitiaUrl(provider: Provider, path: String): HttpUrl = when (provider) {
        Provider.SNCF -> "$sncfBase/$path"
        Provider.IDFM -> "$primBase/v2/navitia/$path"
    }.toHttpUrl()

    companion object {
        const val SNCF = "https://api.sncf.com/v1/coverage/sncf"
        const val PRIM = "https://prim.iledefrance-mobilites.fr/marketplace"
        const val LIVE_FEED_HORIZON = 45 * 60_000L

        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }
}
