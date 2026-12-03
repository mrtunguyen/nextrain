package app.prochaintrain.ui

import android.Manifest
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.prochaintrain.alerts.Notifier
import app.prochaintrain.data.ApiException
import app.prochaintrain.data.BoardError
import app.prochaintrain.data.Provider
import app.prochaintrain.data.Snapshot
import app.prochaintrain.data.Station
import app.prochaintrain.data.Store
import app.prochaintrain.data.TrainRepository
import app.prochaintrain.data.Trip
import app.prochaintrain.widget.TrainWidgetReceiver
import app.prochaintrain.work.Refresher
import app.prochaintrain.work.Scheduler
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val store = Store(application)
    private val repository = TrainRepository()

    val snapshot: StateFlow<Snapshot?> = store.snapshots.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    var refreshing by mutableStateOf(false)
        private set

    fun refresh() {
        if (refreshing) return
        viewModelScope.launch {
            refreshing = true
            try {
                Refresher.run(getApplication(), fetch = true, all = true)
            } finally {
                refreshing = false
            }
        }
    }

    fun saveTrip(trip: Trip) = viewModelScope.launch {
        store.saveTrip(trip)
        Scheduler.ensurePeriodic(getApplication())
        refresh()
    }

    fun deleteTrip(tripId: String) = viewModelScope.launch {
        store.deleteTrip(tripId)
        Notifier.cancel(getApplication(), tripId)
        refresh()
    }

    fun setKey(provider: Provider, key: String) = viewModelScope.launch { store.setKey(provider, key) }

    /** Stations matching [query]; a failure carries the reason. */
    suspend fun search(provider: Provider, query: String): Result<List<Station>> {
        val key = snapshot.value?.key(provider).orEmpty()
        if (key.isBlank()) return Result.failure(ApiException(BoardError.NO_KEY, "no key"))
        return runCatching { repository.searchStations(provider, key, query) }
    }

    /** True if the service accepts [key], false if it rejects it, null if it could not be reached. */
    suspend fun testKey(provider: Provider, key: String): Boolean? =
        runCatching { repository.searchStations(provider, key.trim(), "paris") }.fold(
            onSuccess = { true },
            onFailure = { if ((it as? ApiException)?.error == BoardError.BAD_KEY) false else null },
        )
}

private sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    data class Edit(val tripId: String?) : Screen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { App() } }
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFF9DB8FF))
        else -> lightColorScheme(primary = Color(0xFF0B3D91))
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
private fun App(model: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val snapshot by model.snapshot.collectAsStateWithLifecycle()
    var screenKey by rememberSaveable { mutableStateOf("home") }
    val screen: Screen = when {
        screenKey == "settings" -> Screen.Settings
        screenKey == "new" -> Screen.Edit(null)
        screenKey.startsWith("edit:") -> Screen.Edit(screenKey.removePrefix("edit:"))
        else -> Screen.Home
    }

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !Notifier.enabled(context)) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Fresh departures every time the app comes to the front.
    LifecycleResumeEffect(Unit) {
        model.refresh()
        onPauseOrDispose {}
    }

    BackHandler(enabled = screen != Screen.Home) { screenKey = "home" }

    val data = snapshot ?: return
    when (screen) {
        Screen.Home -> HomeScreen(
            snapshot = data,
            refreshing = model.refreshing,
            onRefresh = model::refresh,
            onSettings = { screenKey = "settings" },
            onAdd = { screenKey = "new" },
            onEdit = { screenKey = "edit:${it.id}" },
            onAddWidget = { pinWidget(context) },
            canPinWidget = canPinWidget(context),
        )
        Screen.Settings -> SettingsScreen(
            snapshot = data,
            onBack = { screenKey = "home" },
            onSetKey = model::setKey,
            onTestKey = model::testKey,
            onAllowNotifications = { openNotificationSettings(context) },
            onAllowExactAlarms = { openExactAlarmSettings(context) },
        )
        is Screen.Edit -> EditScreen(
            existing = data.trips.firstOrNull { it.id == screen.tripId },
            snapshot = data,
            search = model::search,
            onBack = { screenKey = "home" },
            onOpenSettings = { screenKey = "settings" },
            onSave = { trip ->
                model.saveTrip(trip)
                if (trip.alerts.any) requestNotifications()
                screenKey = "home"
            },
            onDelete = { id ->
                model.deleteTrip(id)
                screenKey = "home"
            },
        )
    }
}

private fun canPinWidget(context: Context): Boolean =
    context.getSystemService(AppWidgetManager::class.java).isRequestPinAppWidgetSupported

private fun pinWidget(context: Context) {
    val manager = context.getSystemService(AppWidgetManager::class.java)
    if (manager.isRequestPinAppWidgetSupported) {
        manager.requestPinAppWidget(ComponentName(context, TrainWidgetReceiver::class.java), null, null)
    }
}

private fun openNotificationSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    )
}

private fun openExactAlarmSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri())
        )
    }
}
