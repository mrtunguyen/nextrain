# Prochain Train

An Android app with a home-screen widget that shows the next train for your regular trip in France, and notifies you when it is time to leave, when the train is late or cancelled, and when its platform is announced.

- **SNCF, all of France**: TGV, Intercités, TER, Transilien, from the SNCF open-data API.
- **Paris region**: RER, Transilien, metro, tram, from Île-de-France Mobilités (PRIM).

## Install

1. Build the APK (below) or take `app/build/outputs/apk/debug/app-debug.apk`.
2. Copy it to the phone and open it. Android asks to allow installing from that source the first time.
3. Requires Android 8.0 or later.

## Set up

1. **Get a free API key** for the network you use. Both links are also in the app under Settings.
   - SNCF: <https://numerique.sncf.com/startup/api/token-developpeur/> (5,000 requests a day).
   - Île-de-France Mobilités: create an account on <https://prim.iledefrance-mobilites.fr>, then *Mes jetons d'authentification*.
2. Open the app, go to **Settings**, paste the key and press **Test**.
3. **Add a trip**: pick the departure and arrival stations, the days and hours you usually travel, and the alerts you want.
4. **Add the widget**: press *Add widget* in the app, or long-press the home screen → Widgets → Prochain Train.

Save two trips (to work, back home) and the widget shows whichever matches the time of day. Tap the trip name on the widget to switch by hand, the arrow to refresh, anywhere else to open the app.

## What the widget shows

- Departure time of the next train, with a live countdown that ticks on its own.
- Delay (new time, scheduled time struck through, `+N min`) or *Cancelled*.
- Platform, once announced.
- The three trains after it.
- When the data was last updated, or why it could not be.

The widget resizes from 4×2 down to 2×1.

## Alerts

Alerts apply to trains scheduled inside the trip's *usual travel time*.

| Alert | When |
|---|---|
| Time to leave | A set number of minutes before the train's real departure, so it moves with delays. |
| Delays and cancellations | From 3 minutes late, again if the delay changes by 3 minutes, and when the train is back on time. A cancellation names the next train. |
| Platform announced | When the platform is published, and again if it changes. |

Every alert has a **Done for today** button that silences that trip until tomorrow. On frequent lines, one *time to leave* covers the trains in the following 10 minutes.

## Limits worth knowing

- **Platforms exist only for Paris-region trips.** SNCF's open API does not publish them; no setting can change that.
- **Freshness.** Android allows background work every 15 minutes at most. The app refreshes every 15 minutes, every 5 minutes in the hour before and during your usual travel time, and whenever you tap refresh. A delay announced seconds ago can take a few minutes to reach you.
- **Exact timing.** For *time to leave* to arrive on the minute, allow exact alarms in Settings. Without it Android may deliver it a few minutes late.
- **API quota.** Each refresh costs two requests per trip (three or four in the Paris region). A trip whose travel window covers the whole day uses several hundred requests a day.
- **Battery savers.** Some phones (Xiaomi, Huawei, Samsung) stop background apps aggressively. If the widget stops updating, exempt the app from battery optimisation.

## Build

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # unit and rendering tests
```

Needs JDK 17+ and the Android SDK (platform 36). Or open the folder in Android Studio.

## How it is organised

```
app/src/main/java/app/prochaintrain/
  data/     Models, storage, the API client and the two response parsers
  alerts/   AlertEngine decides what deserves a notification; Notifier shows it
  work/     Refresher (one pass of the background loop), Scheduler (15-min work + alarm)
  widget/   The home-screen widget (Jetpack Glance)
  ui/       The app's three screens (Jetpack Compose)
```

Both services use the Navitia API format (<https://doc.navitia.io>) for journeys. The app asks for the next journeys twice: once with real-time data (actual times; cancelled trains are absent) and once with the timetable (cancelled trains are present and flagged), then merges the two. For the Paris region it also reads the live *stop-monitoring* feed, the only source of platforms.

API keys are stored on the phone only, in the app's private storage.
