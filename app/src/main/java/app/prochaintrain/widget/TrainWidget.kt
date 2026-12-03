package app.prochaintrain.widget

import android.content.Context
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import app.prochaintrain.R
import app.prochaintrain.alerts.clock
import app.prochaintrain.data.Board
import app.prochaintrain.data.BoardError
import app.prochaintrain.data.Departure
import app.prochaintrain.data.Store
import app.prochaintrain.data.Trip
import app.prochaintrain.data.TripPicker
import app.prochaintrain.data.parisTime
import app.prochaintrain.ui.MainActivity
import app.prochaintrain.work.Scheduler

/** Day and night colours of the widget. The two used by the countdown also live in colors.xml. */
private object Palette {
    val surface = ColorProvider(day = Color(0xFFF6F7F9), night = Color(0xFF15181D))
    val text = ColorProvider(day = Color(0xFF12161C), night = Color(0xFFF1F3F5))
    val muted = ColorProvider(day = Color(0xFF5A6370), night = Color(0xFF9BA4B0))
    val late = ColorProvider(day = Color(0xFFB45309), night = Color(0xFFFBBF24))
    val cancelled = ColorProvider(day = Color(0xFFC62828), night = Color(0xFFFF8A80))
    val chip = ColorProvider(day = Color(0xFFE3E7ED), night = Color(0xFF262B33))
    val fallbackBadge = Color(0xFF0B3D91)
}

/** The home-screen widget: the next train of one saved trip, and the ones after it. */
class TrainWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(SMALL, WIDE, FULL))
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = Store(context)
        val initial = store.snapshot()
        provideContent {
            val snapshot by store.snapshots.collectAsState(initial)
            val state = currentState<Preferences>()
            // Reading the tick makes every redraw request recompute against the current time.
            state[TICK]
            val now = System.currentTimeMillis()
            val trip = TripPicker.pick(snapshot.trips, state[PINNED], now)
            WidgetContent(trip, trip?.let { snapshot.boards[it.id] }, now)
        }
    }

    companion object {
        val PINNED = stringPreferencesKey("pinned_trip")
        val TICK = longPreferencesKey("tick")
        private val SMALL = DpSize(110.dp, 48.dp)
        private val WIDE = DpSize(250.dp, 48.dp)
        private val FULL = DpSize(250.dp, 110.dp)

        suspend fun redrawAll(context: Context) {
            val now = System.currentTimeMillis()
            GlanceAppWidgetManager(context).getGlanceIds(TrainWidget::class.java).forEach { id ->
                updateAppWidgetState(context, id) { it[TICK] = now }
            }
            TrainWidget().updateAll(context)
        }

        /** The trips currently on a home screen; only these need refreshing all day. */
        suspend fun shownTripIds(context: Context, trips: List<Trip>, now: Long): Set<String> =
            GlanceAppWidgetManager(context).getGlanceIds(TrainWidget::class.java).mapNotNull { id ->
                val state = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
                TripPicker.pick(trips, state[PINNED], now)?.id
            }.toSet()
    }
}

class TrainWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrainWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        Scheduler.ensurePeriodic(context)
        Scheduler.refreshNow(context)
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Scheduler.refreshNow(context)
    }
}

/** Tapping the trip name shows the next saved trip, e.g. the way home instead of the way in. */
class CycleTripAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val trips = Store(context).snapshot().trips
        val now = System.currentTimeMillis()
        updateAppWidgetState(context, glanceId) { state ->
            val next = TripPicker.cycle(trips, state[TrainWidget.PINNED], now)
            if (next == null) state.remove(TrainWidget.PINNED) else state[TrainWidget.PINNED] = next
            state[TrainWidget.TICK] = now
        }
        TrainWidget().update(context, glanceId)
        Scheduler.refreshNow(context)
    }
}

@Composable
internal fun WidgetContent(trip: Trip?, board: Board?, now: Long) {
    val context = LocalContext.current
    val size = LocalSize.current
    Box(
        modifier = GlanceModifier.fillMaxSize()
            .background(Palette.surface)
            .appWidgetBackground()
            .cornerRadius(22.dp)
            .clickable(actionStartActivity<MainActivity>())
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (trip == null) {
            Text(
                context.getString(R.string.widget_no_trip),
                style = TextStyle(color = Palette.muted, fontSize = 14.sp),
            )
            return@Box
        }
        val upcoming = board?.upcoming(now).orEmpty()
        when {
            size.height < 100.dp && size.width < 200.dp -> Small(upcoming, board, now)
            size.height < 100.dp -> Wide(trip, upcoming, board, now)
            else -> Full(trip, upcoming, board, now)
        }
    }
}

@Composable
private fun Full(trip: Trip, upcoming: List<Departure>, board: Board?, now: Long) {
    val context = LocalContext.current
    Column(GlanceModifier.fillMaxSize()) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                trip.title,
                maxLines = 1,
                style = TextStyle(color = Palette.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                modifier = GlanceModifier.defaultWeight().clickable(actionRunCallback<CycleTripAction>()),
            )
            Image(
                provider = ImageProvider(R.drawable.ic_refresh),
                contentDescription = context.getString(R.string.refresh),
                colorFilter = ColorFilter.tint(Palette.muted),
                modifier = GlanceModifier.size(22.dp).clickable(actionRunCallback<RefreshAction>()),
            )
        }
        Spacer(GlanceModifier.size(4.dp))
        val next = upcoming.firstOrNull()
        if (next == null) {
            Text(boardStatus(context, board), style = TextStyle(color = Palette.text, fontSize = 15.sp))
        } else {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Badge(next)
                Spacer(GlanceModifier.width(8.dp))
                BigTime(next, 30)
                Spacer(GlanceModifier.defaultWeight())
                next.platform?.let { PlatformChip(it) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Countdown(next, now)
                val label = next.label
                if (label.isNotBlank()) {
                    Text(
                        "  ·  $label",
                        maxLines = 1,
                        style = TextStyle(color = Palette.muted, fontSize = 13.sp),
                    )
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            val following = upcoming.drop(1).take(3)
            if (following.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        context.getString(R.string.widget_then) + " ",
                        style = TextStyle(color = Palette.muted, fontSize = 12.sp),
                    )
                    following.forEach { SmallTime(it) }
                }
            }
        }
        Footer(board, hasTrains = next != null)
    }
}

@Composable
private fun Wide(trip: Trip, upcoming: List<Departure>, board: Board?, now: Long) {
    val context = LocalContext.current
    val next = upcoming.firstOrNull()
    Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            trip.title,
            maxLines = 1,
            style = TextStyle(color = Palette.muted, fontSize = 12.sp),
            modifier = GlanceModifier.clickable(actionRunCallback<CycleTripAction>()),
        )
        if (next == null) {
            Text(boardStatus(context, board), maxLines = 1, style = TextStyle(color = Palette.text, fontSize = 14.sp))
        } else {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Badge(next)
                Spacer(GlanceModifier.width(8.dp))
                BigTime(next, 22)
                Spacer(GlanceModifier.width(10.dp))
                Countdown(next, now)
                Spacer(GlanceModifier.defaultWeight())
                next.platform?.let { PlatformChip(it) }
            }
        }
    }
}

@Composable
private fun Small(upcoming: List<Departure>, board: Board?, now: Long) {
    val context = LocalContext.current
    val next = upcoming.firstOrNull()
    Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        if (next == null) {
            Text(boardStatus(context, board), maxLines = 2, style = TextStyle(color = Palette.text, fontSize = 12.sp))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badge(next)
                Spacer(GlanceModifier.width(6.dp))
                BigTime(next, 20)
            }
            Countdown(next, now)
        }
    }
}

/** The expected time, large. A late train also shows its scheduled time struck through. */
@Composable
private fun BigTime(dep: Departure, sizeSp: Int) {
    val context = LocalContext.current
    when {
        dep.cancelled -> {
            Text(
                clock(dep.baseTime),
                style = TextStyle(
                    color = Palette.cancelled, fontSize = sizeSp.sp, fontWeight = FontWeight.Bold,
                    textDecoration = TextDecoration.LineThrough,
                ),
            )
            Text(
                "  " + context.getString(R.string.cancelled),
                maxLines = 1,
                style = TextStyle(color = Palette.cancelled, fontSize = 13.sp, fontWeight = FontWeight.Medium),
            )
        }
        dep.delayMinutes >= 1 -> {
            Text(clock(dep.time), style = TextStyle(color = Palette.late, fontSize = sizeSp.sp, fontWeight = FontWeight.Bold))
            Text(
                "  " + clock(dep.baseTime),
                style = TextStyle(color = Palette.muted, fontSize = 13.sp, textDecoration = TextDecoration.LineThrough),
            )
            Text(
                " +${dep.delayMinutes} min",
                maxLines = 1,
                style = TextStyle(color = Palette.late, fontSize = 13.sp, fontWeight = FontWeight.Medium),
            )
        }
        else -> Text(clock(dep.time), style = TextStyle(color = Palette.text, fontSize = sizeSp.sp, fontWeight = FontWeight.Bold))
    }
}

@Composable
private fun SmallTime(dep: Departure) {
    val style = when {
        dep.cancelled -> TextStyle(color = Palette.cancelled, fontSize = 13.sp, textDecoration = TextDecoration.LineThrough)
        dep.delayMinutes >= 1 -> TextStyle(color = Palette.late, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        else -> TextStyle(color = Palette.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
    val time = if (dep.cancelled) clock(dep.baseTime) else clock(dep.time)
    val delay = if (!dep.cancelled && dep.delayMinutes >= 1) " +${dep.delayMinutes}" else ""
    Text("$time$delay   ", style = style)
}

/** Line or train-type badge in the line's own colour. */
@Composable
private fun Badge(dep: Departure) {
    val background = parseColor(dep.color)?.takeUnless { it.luminance() < 0.02f && dep.line.isBlank() } ?: Palette.fallbackBadge
    val foreground = parseColor(dep.textColor)?.takeIf { it != background }
        ?: if (background.luminance() > 0.5f) Color.Black else Color.White
    Box(
        modifier = GlanceModifier.background(background).cornerRadius(6.dp).padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            dep.badge,
            maxLines = 1,
            style = TextStyle(color = androidx.glance.unit.ColorProvider(foreground), fontSize = 12.sp, fontWeight = FontWeight.Bold),
        )
    }
}

@Composable
private fun PlatformChip(platform: String) {
    val context = LocalContext.current
    Box(
        modifier = GlanceModifier.background(Palette.chip).cornerRadius(8.dp).padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            context.getString(R.string.platform, platform),
            maxLines = 1,
            style = TextStyle(color = Palette.text, fontSize = 13.sp, fontWeight = FontWeight.Bold),
        )
    }
}

/** "in 12:34", ticking by itself for trains within the hour; a plain label beyond that. */
@Composable
private fun Countdown(dep: Departure, now: Long) {
    val context = LocalContext.current
    val remaining = dep.time - now
    val style = TextStyle(color = Palette.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    when {
        dep.cancelled -> Unit
        remaining <= 0 -> Text(context.getString(R.string.widget_leaving), style = style)
        remaining < 3_600_000L -> {
            val views = RemoteViews(context.packageName, R.layout.widget_countdown).apply {
                setChronometer(
                    R.id.countdown,
                    SystemClock.elapsedRealtime() + remaining,
                    context.getString(R.string.widget_in_format),
                    true,
                )
                setChronometerCountDown(R.id.countdown, true)
            }
            AndroidRemoteViews(views)
        }
        else -> {
            val day = parisTime(dep.time).toLocalDate()
            val today = parisTime(now).toLocalDate()
            val text = if (day != today) context.getString(R.string.widget_tomorrow)
            else context.getString(R.string.widget_in_hours, (remaining / 3_600_000L).toInt(), ((remaining / 60_000L) % 60).toInt())
            Text(text, style = style)
        }
    }
}

/** Age of the data. An error is repeated here only when trains are shown above it. */
@Composable
private fun Footer(board: Board?, hasTrains: Boolean) {
    val context = LocalContext.current
    val error = board?.error
    val text = when {
        board == null || board.fetchedAt == 0L -> return
        error != null && !hasTrains -> return
        error != null -> boardStatus(context, board)
        else -> context.getString(R.string.widget_updated, clock(board.fetchedAt))
    }
    Text(text, maxLines = 1, style = TextStyle(color = if (error != null) Palette.late else Palette.muted, fontSize = 11.sp))
}

/** One line saying why there is nothing, or nothing fresh, to show. */
fun boardStatus(context: Context, board: Board?): String {
    if (board == null) return context.getString(R.string.widget_loading)
    val since = if (board.fetchedAt > 0) " · " + context.getString(R.string.widget_data_from, clock(board.fetchedAt)) else ""
    return when (board.error) {
        BoardError.NO_KEY -> context.getString(R.string.error_no_key)
        BoardError.BAD_KEY -> context.getString(R.string.error_bad_key)
        BoardError.QUOTA -> context.getString(R.string.error_quota) + since
        BoardError.NETWORK -> context.getString(R.string.error_network) + since
        BoardError.SERVER -> context.getString(R.string.error_server) + since
        null -> if (board.fetchedAt == 0L) context.getString(R.string.widget_loading) else context.getString(R.string.widget_no_train)
    }
}

private fun parseColor(hex: String?): Color? {
    val clean = hex?.trim()?.removePrefix("#") ?: return null
    if (clean.length != 6) return null
    return clean.toLongOrNull(16)?.let { Color(0xFF000000 or it) }
}
