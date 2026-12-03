package app.prochaintrain.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.prochaintrain.R
import app.prochaintrain.alerts.Notifier
import app.prochaintrain.alerts.clock
import app.prochaintrain.data.AlertPrefs
import app.prochaintrain.data.ApiException
import app.prochaintrain.data.Board
import app.prochaintrain.data.BoardError
import app.prochaintrain.data.Departure
import app.prochaintrain.data.Provider
import app.prochaintrain.data.Snapshot
import app.prochaintrain.data.Station
import app.prochaintrain.data.Trip
import app.prochaintrain.widget.boardStatus
import app.prochaintrain.work.Scheduler
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

private const val SNCF_KEY_URL = "https://numerique.sncf.com/startup/api/token-developpeur/"
private const val PRIM_KEY_URL = "https://prim.iledefrance-mobilites.fr/fr/mes-jetons-authentification"

// ───────────────────────────── Home ─────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    snapshot: Snapshot,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (Trip) -> Unit,
    onAddWidget: () -> Unit,
    canPinWidget: Boolean,
) {
    // Re-evaluate "in 12 min" and drop departed trains while the screen stays open.
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(15_000)
            value = System.currentTimeMillis()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !refreshing) {
                        if (refreshing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh))
                    }
                    TextButton(onClick = onSettings) { Text(stringResource(R.string.settings)) }
                },
            )
        },
        floatingActionButton = {
            if (snapshot.trips.isNotEmpty()) {
                ExtendedFloatingActionButton(onClick = onAdd) { Text(stringResource(R.string.add_trip)) }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (snapshot.sncfKey.isBlank() && snapshot.idfmKey.isBlank()) {
                item {
                    NoticeCard(
                        title = stringResource(R.string.keys_title),
                        text = stringResource(R.string.home_keys_missing),
                        action = stringResource(R.string.open_settings),
                        onAction = onSettings,
                    )
                }
            }
            if (snapshot.trips.isEmpty()) {
                item {
                    NoticeCard(
                        title = stringResource(R.string.home_empty_title),
                        text = stringResource(R.string.home_empty_text),
                        action = stringResource(R.string.add_trip),
                        onAction = onAdd,
                    )
                }
            }
            items(snapshot.trips, key = { it.id }) { trip ->
                TripCard(trip, snapshot.boards[trip.id], now, onClick = { onEdit(trip) })
            }
            if (snapshot.trips.isNotEmpty()) {
                item {
                    NoticeCard(
                        title = stringResource(R.string.home_widget_title),
                        text = stringResource(R.string.home_widget_text),
                        action = stringResource(R.string.add_widget).takeIf { canPinWidget },
                        onAction = onAddWidget,
                    )
                }
            }
        }
    }
}

@Composable
private fun NoticeCard(title: String, text: String, action: String?, onAction: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (action != null) {
                Spacer(Modifier.height(12.dp))
                Button(onClick = onAction) { Text(action) }
            }
        }
    }
}

@Composable
private fun TripCard(trip: Trip, board: Board?, now: Long, onClick: () -> Unit) {
    val context = LocalContext.current
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(trip.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                providerName(trip.provider) + " · " + windowSummary(trip.alerts),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            val upcoming = board?.upcoming(now).orEmpty().take(4)
            if (upcoming.isEmpty()) {
                Text(boardStatus(context, board), style = MaterialTheme.typography.bodyMedium)
            } else {
                upcoming.forEachIndexed { index, departure ->
                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    DepartureRow(departure, now)
                }
                if (board?.error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        boardStatus(context, board),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun DepartureRow(dep: Departure, now: Long) {
    val late = Color(0xFFB45309).takeIf { MaterialTheme.colorScheme.surface.luminance() > 0.5f } ?: Color(0xFFFBBF24)
    Row(verticalAlignment = Alignment.CenterVertically) {
        LineBadge(dep)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    dep.cancelled -> {
                        Text(
                            clock(dep.baseTime),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error,
                            textDecoration = TextDecoration.LineThrough,
                        )
                        Text(
                            "  " + stringResource(R.string.cancelled),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    dep.delayMinutes >= 1 -> {
                        Text(clock(dep.time), style = MaterialTheme.typography.titleMedium, color = late, fontWeight = FontWeight.Bold)
                        Text(
                            "  " + clock(dep.baseTime),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textDecoration = TextDecoration.LineThrough,
                        )
                        Text(" +${dep.delayMinutes} min", style = MaterialTheme.typography.bodyMedium, color = late)
                    }
                    else -> Text(clock(dep.time), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
            val detail = listOf(dep.label, dep.cause.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
            if (detail.isNotBlank()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            if (!dep.cancelled) {
                val minutes = ((dep.time - now + 59_999) / 60_000L).toInt()
                if (minutes in 0..59) Text(stringResource(R.string.in_minutes, minutes), style = MaterialTheme.typography.bodyMedium)
            }
            dep.platform?.let {
                Text(stringResource(R.string.platform, it), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun LineBadge(dep: Departure) {
    val fallback = MaterialTheme.colorScheme.primary
    val background = hexColor(dep.color)?.takeUnless { it.luminance() < 0.02f && dep.line.isBlank() } ?: fallback
    val foreground = if (background.luminance() > 0.5f) Color.Black else Color.White
    Box(
        Modifier.clip(RoundedCornerShape(6.dp)).background(background).padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(dep.badge, color = foreground, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}

private fun hexColor(hex: String?): Color? {
    val clean = hex?.trim()?.removePrefix("#") ?: return null
    if (clean.length != 6) return null
    return clean.toLongOrNull(16)?.let { Color(0xFF000000 or it) }
}

@Composable
private fun providerName(provider: Provider): String =
    stringResource(if (provider == Provider.SNCF) R.string.provider_sncf_short else R.string.provider_idfm_short)

@Composable
private fun windowSummary(prefs: AlertPrefs): String {
    val window = "${dayRange(prefs.days)} ${minuteLabel(prefs.startMinute)}–${minuteLabel(prefs.endMinute)}"
    return if (prefs.any) window else window + " · " + stringResource(R.string.alerts_off)
}

private fun dayName(day: Int): String = DayOfWeek.of(day).getDisplayName(TextStyle.SHORT, Locale.getDefault())

private fun dayRange(days: Set<Int>): String {
    val sorted = days.sorted()
    if (sorted.isEmpty()) return "—"
    val contiguous = sorted.size > 2 && sorted.last() - sorted.first() == sorted.size - 1
    return if (contiguous) "${dayName(sorted.first())}–${dayName(sorted.last())}" else sorted.joinToString(" ") { dayName(it) }
}

private fun minuteLabel(minute: Int): String = "%02d:%02d".format(minute / 60, minute % 60)

// ───────────────────────────── Edit a trip ─────────────────────────────

@Serializable
private data class Draft(
    val provider: Provider,
    val from: Station? = null,
    val to: Station? = null,
    val directOnly: Boolean = true,
    val alerts: AlertPrefs = AlertPrefs(),
)

private val LEAD_CHOICES = listOf(2, 3, 5, 8, 10, 12, 15, 20, 25, 30, 45, 60)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditScreen(
    existing: Trip?,
    snapshot: Snapshot,
    search: suspend (Provider, String) -> Result<List<Station>>,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onSave: (Trip) -> Unit,
    onDelete: (String) -> Unit,
) {
    // The draft is kept as text so it survives rotation and process death.
    var draftText by rememberSaveable {
        val initial = existing?.let { Draft(it.provider, it.from, it.to, it.directOnly, it.alerts) }
            ?: Draft(if (snapshot.sncfKey.isBlank() && snapshot.idfmKey.isNotBlank()) Provider.IDFM else Provider.SNCF)
        mutableStateOf(Json.encodeToString(Draft.serializer(), initial))
    }
    val draft = remember(draftText) { Json.decodeFromString(Draft.serializer(), draftText) }
    fun update(next: Draft) { draftText = Json.encodeToString(Draft.serializer(), next) }
    fun updateAlerts(next: AlertPrefs) = update(draft.copy(alerts = next))

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (existing == null) R.string.new_trip else R.string.edit_trip)) },
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Provider.entries.forEach { provider ->
                    FilterChip(
                        selected = draft.provider == provider,
                        onClick = { if (draft.provider != provider) update(draft.copy(provider = provider, from = null, to = null)) },
                        label = { Text(providerName(provider)) },
                    )
                }
            }
            Text(
                stringResource(if (draft.provider == Provider.SNCF) R.string.provider_sncf else R.string.provider_idfm),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            StationPicker(stringResource(R.string.from), draft.provider, draft.from, search, onOpenSettings) { update(draft.copy(from = it)) }
            StationPicker(stringResource(R.string.to), draft.provider, draft.to, search, onOpenSettings) { update(draft.copy(to = it)) }
            if (draft.from != null && draft.to != null) {
                TextButton(onClick = { update(draft.copy(from = draft.to, to = draft.from)) }) { Text(stringResource(R.string.swap)) }
            }
            SwitchRow(stringResource(R.string.direct_only), null, draft.directOnly) { update(draft.copy(directOnly = it)) }

            HorizontalDivider()
            Text(stringResource(R.string.usual_time), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.usual_time_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DayPicker(draft.alerts.days) { updateAlerts(draft.alerts.copy(days = it)) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.window_between))
                TimeButton(draft.alerts.startMinute) { updateAlerts(draft.alerts.copy(startMinute = it)) }
                Text(stringResource(R.string.window_and))
                TimeButton(draft.alerts.endMinute) { updateAlerts(draft.alerts.copy(endMinute = it)) }
            }

            HorizontalDivider()
            Text(stringResource(R.string.alerts), style = MaterialTheme.typography.titleMedium)
            SwitchRow(
                stringResource(R.string.alert_leave),
                stringResource(R.string.alert_leave_help, draft.alerts.leaveMinutes),
                draft.alerts.leave,
            ) { updateAlerts(draft.alerts.copy(leave = it)) }
            if (draft.alerts.leave) {
                val index = LEAD_CHOICES.indexOfFirst { it >= draft.alerts.leaveMinutes }.coerceAtLeast(0)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { updateAlerts(draft.alerts.copy(leaveMinutes = LEAD_CHOICES[index - 1])) },
                        enabled = index > 0,
                    ) { Text("−") }
                    Text("${draft.alerts.leaveMinutes} min", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(
                        onClick = { updateAlerts(draft.alerts.copy(leaveMinutes = LEAD_CHOICES[index + 1])) },
                        enabled = index < LEAD_CHOICES.lastIndex,
                    ) { Text("+") }
                }
            }
            SwitchRow(stringResource(R.string.alert_delays), null, draft.alerts.delays) { updateAlerts(draft.alerts.copy(delays = it)) }
            SwitchRow(
                stringResource(R.string.alert_platform),
                stringResource(R.string.alert_platform_sncf_note).takeIf { draft.provider == Provider.SNCF },
                draft.alerts.platform && draft.provider == Provider.IDFM,
                enabled = draft.provider == Provider.IDFM,
            ) { updateAlerts(draft.alerts.copy(platform = it)) }

            Spacer(Modifier.height(4.dp))
            val from = draft.from
            val to = draft.to
            Button(
                onClick = {
                    if (from != null && to != null) {
                        onSave(Trip(existing?.id ?: UUID.randomUUID().toString(), draft.provider, from, to, draft.directOnly, draft.alerts))
                    }
                },
                enabled = from != null && to != null && from.id != to.id,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.save)) }
            if (existing != null) {
                TextButton(onClick = { onDelete(existing.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
}

@Composable
private fun SwitchRow(title: String, help: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (help != null) {
                Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun DayPicker(days: Set<Int>, onChange: (Set<Int>) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        (1..7).forEach { day ->
            val selected = day in days
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onChange(if (selected) days - day else days + day) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    DayOfWeek.of(day).getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeButton(minute: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text(minuteLabel(minute)) }
    if (open) {
        val state = rememberTimePickerState(initialHour = minute / 60, initialMinute = minute % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = { onChange(state.hour * 60 + state.minute); open = false }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
            text = { TimePicker(state) },
        )
    }
}

@Composable
private fun StationPicker(
    label: String,
    provider: Provider,
    station: Station?,
    search: suspend (Provider, String) -> Result<List<Station>>,
    onOpenSettings: () -> Unit,
    onPick: (Station?) -> Unit,
) {
    if (station != null) {
        OutlinedCard(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(station.name, style = MaterialTheme.typography.bodyLarge)
                }
                TextButton(onClick = { onPick(null) }) { Text(stringResource(R.string.change)) }
            }
        }
        return
    }

    var query by rememberSaveable(provider) { mutableStateOf("") }
    var results by remember(provider) { mutableStateOf<Result<List<Station>>?>(null) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(query, provider) {
        if (query.trim().length < 2) {
            results = null
            searching = false
            return@LaunchedEffect
        }
        delay(350) // wait for a pause in typing
        searching = true
        results = search(provider, query.trim())
        searching = false
    }

    Column {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(label) },
            placeholder = { Text(stringResource(R.string.search_station)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            trailingIcon = { if (searching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) },
            modifier = Modifier.fillMaxWidth(),
        )
        val outcome = results ?: return@Column
        outcome.fold(
            onSuccess = { stations ->
                if (stations.isEmpty()) {
                    Text(
                        stringResource(R.string.no_results),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                stations.forEach { found ->
                    Text(
                        found.name,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(found) }.padding(horizontal = 4.dp, vertical = 12.dp),
                    )
                }
            },
            onFailure = { error ->
                val noKey = (error as? ApiException)?.error.let { it == BoardError.NO_KEY || it == BoardError.BAD_KEY }
                Text(
                    if (noKey) stringResource(R.string.search_needs_key, providerName(provider)) else stringResource(R.string.search_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (noKey) TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.open_settings)) }
            },
        )
    }
}

// ───────────────────────────── Settings ─────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    snapshot: Snapshot,
    onBack: () -> Unit,
    onSetKey: (Provider, String) -> Unit,
    onTestKey: suspend (Provider, String) -> Boolean?,
    onAllowNotifications: () -> Unit,
    onAllowExactAlarms: () -> Unit,
) {
    val context = LocalContext.current
    // Permissions can change while the user is away in system settings: re-read on return.
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    val notificationsOn = remember(resumes) { Notifier.enabled(context) }
    val exactAlarmsOn = remember(resumes) { Scheduler.canUseExactAlarms(context) }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.settings)) }, navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.keys_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.keys_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            KeyField(stringResource(R.string.key_sncf_label), snapshot.sncfKey, SNCF_KEY_URL, { onSetKey(Provider.SNCF, it) }) { onTestKey(Provider.SNCF, it) }
            KeyField(stringResource(R.string.key_idfm_label), snapshot.idfmKey, PRIM_KEY_URL, { onSetKey(Provider.IDFM, it) }) { onTestKey(Provider.IDFM, it) }

            HorizontalDivider()
            Text(stringResource(R.string.permissions_title), style = MaterialTheme.typography.titleMedium)
            if (notificationsOn && exactAlarmsOn) {
                Text(stringResource(R.string.perm_all_good), style = MaterialTheme.typography.bodyMedium)
            }
            if (!notificationsOn) PermissionRow(stringResource(R.string.perm_notifications_off), onAllowNotifications)
            if (!exactAlarmsOn) PermissionRow(stringResource(R.string.perm_exact_off), onAllowExactAlarms)
        }
    }
}

@Composable
private fun PermissionRow(text: String, onAllow: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = 12.dp))
        OutlinedButton(onClick = onAllow) { Text(stringResource(R.string.allow)) }
    }
}

@Composable
private fun KeyField(label: String, saved: String, url: String, onChange: (String) -> Unit, test: suspend (String) -> Boolean?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var value by rememberSaveable { mutableStateOf(saved) }
    var testing by remember { mutableStateOf(false) }
    // null = not tested yet; otherwise the string resource describing the result.
    var verdict by remember { mutableStateOf<Int?>(null) }
    Column {
        OutlinedTextField(
            value = value,
            onValueChange = {
                value = it.trim()
                verdict = null
                onChange(value)
            },
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }) {
                Text(stringResource(R.string.get_key))
            }
            TextButton(
                enabled = value.isNotBlank() && !testing,
                onClick = {
                    scope.launch {
                        testing = true
                        verdict = when (test(value)) {
                            true -> R.string.key_ok
                            false -> R.string.key_bad
                            null -> R.string.key_unreachable
                        }
                        testing = false
                    }
                },
            ) { Text(stringResource(R.string.test_key)) }
            if (testing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            verdict?.let {
                Text(
                    stringResource(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it == R.string.key_ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
