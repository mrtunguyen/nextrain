package app.prochaintrain

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import androidx.glance.testing.unit.hasTextEqualTo
import androidx.test.core.app.ApplicationProvider
import app.prochaintrain.alerts.clock
import app.prochaintrain.data.Board
import app.prochaintrain.data.BoardError
import app.prochaintrain.data.Departure
import app.prochaintrain.data.Provider
import app.prochaintrain.data.Snapshot
import app.prochaintrain.data.Station
import app.prochaintrain.data.Trip
import app.prochaintrain.ui.EditScreen
import app.prochaintrain.ui.HomeScreen
import app.prochaintrain.ui.SettingsScreen
import app.prochaintrain.widget.WidgetContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Builds the real widget and screens on the JVM, to catch anything that would crash or
 * go missing on a phone: every size of the widget, and each screen of the app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class UiRenderTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val now = System.currentTimeMillis()
    private fun inMinutes(m: Int) = now + m * 60_000L

    private val trip = Trip("t", Provider.IDFM, Station("a", "Châtelet les Halles (Paris)"), Station("b", "La Défense (Puteaux)"))
    private val late = Departure(
        key = "1", baseTime = inMinutes(12), time = inMinutes(22), mode = "RER", line = "A", headsign = "ZEUS",
        color = "E3051C", platform = "2", cause = "Panne de signalisation",
    )
    private val gone = Departure(key = "2", baseTime = inMinutes(30), time = inMinutes(30), mode = "RER", line = "A", cancelled = true)
    private val onTime = Departure(key = "3", baseTime = inMinutes(45), time = inMinutes(45), mode = "RER", line = "A", headsign = "ZARA")
    private val board = Board("t", fetchedAt = now, departures = listOf(late, gone, onTime))

    // ── Widget ──

    @Test
    fun `full widget shows the next train, its delay, platform and the following trains`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(250.dp, 110.dp))
        provideComposable { WidgetContent(trip, board, now) }

        onNode(hasText("Châtelet les Halles → La Défense")).assertExists()
        onNode(hasText(clock(late.time))).assertExists()
        onNode(hasText("+10 min")).assertExists()
        onNode(hasText("Platform 2")).assertExists()
        onNode(hasText("RER ZEUS")).assertExists()
        onNode(hasText(clock(gone.baseTime))).assertExists()
        onNode(hasText(clock(onTime.time))).assertExists()
        onNode(hasText("Updated ${clock(now)}")).assertExists()
    }

    @Test
    fun `wide and small widgets keep the essentials`() {
        for (size in listOf(DpSize(250.dp, 48.dp), DpSize(110.dp, 48.dp))) {
            runGlanceAppWidgetUnitTest {
                setContext(context)
                setAppWidgetSize(size)
                provideComposable { WidgetContent(trip, board, now) }
                onNode(hasText(clock(late.time))).assertExists()
                onNode(hasTextEqualTo("A")).assertExists()
            }
        }
    }

    @Test
    fun `a cancelled next train says so instead of counting down`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(250.dp, 110.dp))
        provideComposable { WidgetContent(trip, board.copy(departures = listOf(gone, onTime)), now) }
        onNode(hasText("Cancelled")).assertExists()
    }

    @Test
    fun `widget explains itself when there is no trip, no key or no network`() {
        fun shows(text: String, trip: Trip?, board: Board?) = runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(DpSize(250.dp, 110.dp))
            provideComposable { WidgetContent(trip, board, now) }
            onNode(hasText(text)).assertExists()
        }
        shows("Open the app to add a trip", null, null)
        shows("Loading", trip, null)
        shows("Add your API key in the app", trip, Board("t", error = BoardError.NO_KEY))
        shows("No upcoming train found", trip, Board("t", fetchedAt = now))
        // Offline with trains already known: they stay, with a note about their age.
        shows("Offline · data from ${clock(now)}", trip, board.copy(error = BoardError.NETWORK))
        shows(clock(late.time), trip, board.copy(error = BoardError.NETWORK))
    }

    // ── App screens ──

    @Test
    fun `home lists the trip with its departures`() {
        compose.setContent {
            MaterialTheme {
                HomeScreen(Snapshot(listOf(trip), mapOf("t" to board), idfmKey = "k"), false, {}, {}, {}, {}, {}, true)
            }
        }
        compose.onNodeWithText("Châtelet les Halles → La Défense").assertIsDisplayed()
        compose.onNodeWithText(clock(late.time)).assertIsDisplayed()
        compose.onNodeWithText("+10 min", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Platform 2").assertIsDisplayed()
        compose.onNodeWithText("Cancelled", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Panne de signalisation", substring = true).assertIsDisplayed()
    }

    @Test
    fun `first launch asks for a key and a trip`() {
        var opened = ""
        compose.setContent {
            MaterialTheme { HomeScreen(Snapshot(), false, {}, { opened = "settings" }, { opened = "add" }, {}, {}, true) }
        }
        compose.onNodeWithText("Save your regular trip").assertIsDisplayed()
        compose.onNodeWithText("Add API key").performClick()
        assertEquals("settings", opened)
        compose.onNodeWithText("Add a trip").performClick()
        assertEquals("add", opened)
    }

    @Test
    fun `a new trip cannot be saved before both stations are chosen`() {
        compose.setContent {
            MaterialTheme { EditScreen(null, Snapshot(sncfKey = "k"), { _, _ -> Result.success(emptyList()) }, {}, {}, {}, {}) }
        }
        compose.onNodeWithText("New trip").assertIsDisplayed()
        compose.onNodeWithText("From").assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun `an existing trip opens with its stations and saves with the same identity`() {
        var saved: Trip? = null
        compose.setContent {
            MaterialTheme { EditScreen(trip, Snapshot(listOf(trip)), { _, _ -> Result.success(emptyList()) }, {}, {}, { saved = it }, {}) }
        }
        compose.onNodeWithText("Châtelet les Halles (Paris)").assertExists()
        compose.onNodeWithText("Swap direction").performScrollTo().performClick()
        compose.onNodeWithText("Save").performScrollTo().performClick()
        assertEquals(trip.copy(from = trip.to, to = trip.from), saved)
    }

    @Test
    fun `settings show both key fields`() {
        compose.setContent {
            MaterialTheme { SettingsScreen(Snapshot(sncfKey = "abc"), {}, { _, _ -> }, { _, _ -> true }, {}, {}) }
        }
        compose.onNodeWithText("SNCF API key").assertExists()
        compose.onNodeWithText("Île-de-France Mobilités (PRIM) API key").assertExists()
        compose.onNodeWithText("abc").assertExists()
    }
}
