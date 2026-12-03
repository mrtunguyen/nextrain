package app.prochaintrain.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.prochaintrain.alerts.TripAlertState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "train")

/** Everything the app shows at a given moment. */
data class Snapshot(
    val trips: List<Trip> = emptyList(),
    val boards: Map<String, Board> = emptyMap(),
    val sncfKey: String = "",
    val idfmKey: String = "",
) {
    fun key(provider: Provider): String = if (provider == Provider.SNCF) sncfKey else idfmKey
}

/** All persisted state: API keys, saved trips, last known departures, what was already notified. */
class Store(context: Context) {
    private val data = context.applicationContext.dataStore

    val snapshots: Flow<Snapshot> = data.data.map(::snapshot).distinctUntilChanged()

    suspend fun snapshot(): Snapshot = snapshot(data.data.first())

    private fun snapshot(p: Preferences) = Snapshot(
        trips = decode(p[TRIPS], TRIPS_FORMAT) ?: emptyList(),
        boards = decode(p[BOARDS], BOARDS_FORMAT) ?: emptyMap(),
        sncfKey = p[SNCF_KEY].orEmpty(),
        idfmKey = p[IDFM_KEY].orEmpty(),
    )

    suspend fun setKey(provider: Provider, key: String) {
        data.edit { it[if (provider == Provider.SNCF) SNCF_KEY else IDFM_KEY] = key.trim() }
    }

    suspend fun saveTrip(trip: Trip) = data.edit { p ->
        val trips = decode(p[TRIPS], TRIPS_FORMAT) ?: emptyList()
        val updated = if (trips.any { it.id == trip.id }) trips.map { if (it.id == trip.id) trip else it } else trips + trip
        p[TRIPS] = JSON.encodeToString(TRIPS_FORMAT, updated)
    }

    suspend fun deleteTrip(tripId: String) = data.edit { p ->
        p[TRIPS] = JSON.encodeToString(TRIPS_FORMAT, (decode(p[TRIPS], TRIPS_FORMAT) ?: emptyList()).filterNot { it.id == tripId })
        p[BOARDS] = JSON.encodeToString(BOARDS_FORMAT, (decode(p[BOARDS], BOARDS_FORMAT) ?: emptyMap()) - tripId)
        p[ALERTS] = JSON.encodeToString(ALERTS_FORMAT, (decode(p[ALERTS], ALERTS_FORMAT) ?: emptyMap()) - tripId)
    }

    suspend fun saveBoards(boards: Collection<Board>) {
        if (boards.isEmpty()) return
        data.edit { p ->
            val all = (decode(p[BOARDS], BOARDS_FORMAT) ?: emptyMap()) + boards.associateBy { it.tripId }
            p[BOARDS] = JSON.encodeToString(BOARDS_FORMAT, all)
        }
    }

    suspend fun alertStates(): Map<String, TripAlertState> =
        decode(data.data.first()[ALERTS], ALERTS_FORMAT) ?: emptyMap()

    suspend fun saveAlertStates(states: Map<String, TripAlertState>) {
        data.edit { it[ALERTS] = JSON.encodeToString(ALERTS_FORMAT, states) }
    }

    /** Silences one trip's alerts for the given day (ISO date in Paris time). */
    suspend fun muteTrip(tripId: String, day: String) = data.edit { p ->
        val states = decode(p[ALERTS], ALERTS_FORMAT) ?: emptyMap()
        val state = (states[tripId] ?: TripAlertState()).copy(mutedDay = day)
        p[ALERTS] = JSON.encodeToString(ALERTS_FORMAT, states + (tripId to state))
    }

    private fun <T> decode(text: String?, format: kotlinx.serialization.KSerializer<T>): T? =
        text?.let { runCatching { JSON.decodeFromString(format, it) }.getOrNull() }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
        val TRIPS_FORMAT = ListSerializer(Trip.serializer())
        val BOARDS_FORMAT = MapSerializer(String.serializer(), Board.serializer())
        val ALERTS_FORMAT = MapSerializer(String.serializer(), TripAlertState.serializer())
        val TRIPS = stringPreferencesKey("trips")
        val BOARDS = stringPreferencesKey("boards")
        val ALERTS = stringPreferencesKey("alerts")
        val SNCF_KEY = stringPreferencesKey("sncf_key")
        val IDFM_KEY = stringPreferencesKey("idfm_key")
    }
}
