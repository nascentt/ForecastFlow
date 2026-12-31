# Forecast Flow

Forecast Flow is an Android weather app focused on current conditions, hourly forecasts, and selectable weather-data sources. It is not affiliated with DWD, Bright Sky, MET Norway, the U.S. National Weather Service, MeteoAlarm, or Open-Meteo.

## Screenshots

<p align="center">
  <img src="docs/screenshots/forecastflow-overview.png" width="320" alt="Forecast Flow current conditions card" />
  <img src="docs/screenshots/forecastflow-weekly.png" width="320" alt="Forecast Flow showing its hourly cards and seven-day weather outlook" />
</p>
<p align="center"><em>Current conditions · Hourly and weekly outlook</em></p>

## Features

- Current conditions, hourly outlook, and a seven-day summary.
- Two home-screen weather widgets: a compact 2×1 glance tile with city, icon, and large temperature, and a larger resizable card with a 3×2 default footprint that keeps current conditions compact and uses the extra room for a short next-hours forecast. Each widget instance has its own background-transparency slider, defaulting to 10%. Both read the on-device cache, update when the app or scheduled background poll loads forecast data, and make no weather network requests. Tap either to open Forecast Flow.
- Choose a forecast provider: Open-Meteo, Bright Sky / DWD, Yr / MET Norway, or Weather.gov / U.S. National Weather Service.
- Set and save the forecast location from Settings by searching for a city or postal code; no device-location permission is requested.
- Choose Celsius or Fahrenheit; the initial choice follows Android's regional measurement convention and is saved when changed.
- Configure official severe-weather alerts from MeteoAlarm or the U.S. National Weather Service. Automatic mode chooses NWS for U.S. locations and MeteoAlarm for supported European countries.
- Severe-alert checks run during scheduled background and manual forecast refreshes while alerts are enabled. Background checks depend on Android scheduling and network availability. Android notification permission is required on Android 13 and newer.
- Choose a forecast polling interval of 30 minutes (default), 1 hour, 3 hours, 6 hours, or 12 hours. After the app is first opened or a widget is added, Android JobScheduler registers a persistent, network-constrained background forecast job. Its interval is the selected value or a longer provider minimum. This is best-effort periodic polling, not an exact timer: Android may defer jobs for power or network conditions, and force-stopping the app prevents runs until it is opened again. Opening the app loads saved data and fetches if stale; pulling down forces a network request, subject to a hidden five-minute cooldown. The widget updates when the app or a background poll loads forecast data; it does not run its own timer or fetch weather.
- Forecast data is cached on-device and provider attribution is shown in the app.
- Provider adapters normalize responses into a shared forecast model, keeping the UI independent of provider-specific formats.
- Minimum supported version: Android 9 (API 28).

Location, forecast source, refresh interval, unit, and alert preferences live in the dedicated **Settings** screen, opened from the minimal hamburger menu. The main screen stays focused on forecast information.

Forecast Flow uses original layouts, colors, and native text weather symbols.

## Build and test

Requirements: JDK 17 or later and Android SDK Platform 37. Open this folder in Android Studio, or run the Gradle wrapper from the project root:

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon --console=plain
```

On Windows, use `gradlew.bat` with the same task arguments. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions runs unit tests and assembles the debug APK on pushes to `main`, pull requests, and manual dispatches.

## Weather data, alert coverage, and privacy

The selected place and forecast responses are stored on-device; the app does not request device-location permission. Forecast network requests (scheduled or manual) send the saved coordinates to the selected provider. NWS alert lookups also send coordinates to the NWS active-alert endpoint. MeteoAlarm requests use the selected country's public feed and filter results locally. Location searches send the entered query to Open-Meteo's geocoding service. The widget has no independent polling timer; it is updated when forecast data is loaded into the app cache.

- **Open-Meteo:** global forecast and geocoding service; attribution is shown in-app. The free API is for non-commercial use, has request limits, and requires CC BY 4.0 attribution. See [Open-Meteo terms](https://open-meteo.com/en/terms).
- **Bright Sky / DWD:** Bright Sky relays German Weather Service data. Coverage is broad, with the strongest forecast detail in Germany. See [Bright Sky documentation](https://brightsky.dev/docs/) and follow the source-data terms.
- **Yr / MET Norway:** global forecast service with a conservative three-hour cache interval. See [MET Norway API terms](https://api.met.no/doc/TermsOfService).
- **Weather.gov / NWS:** forecast and active-alert coverage is limited to the United States. See the [NWS API documentation](https://www.weather.gov/documentation/services-web-api).
- **MeteoAlarm:** official warning feeds for supported European countries. Coverage varies by country; the app uses public country Atom feeds, not the protected EDR locations API.

NWS notifications are limited to alerts marked Actual with Severe or Extreme severity. MeteoAlarm entries explicitly marked non-Actual or already expired are excluded; Minor through Extreme severity may be shown. Warning IDs are deduplicated against a stored set capped at 300 entries; disabling alerts cancels current alert notifications and clears that history. MeteoAlarm matching accepts a saved coordinate inside a feed polygon or an area description containing the saved place or region; the text fallback can match more broadly than the polygon.

Severe alerts are checked during scheduled or manual forecast refreshes, but delivery depends on supported feed coverage, network access, Android scheduling, and notification permission. They are not a guaranteed or continuous emergency-warning service. Keep official local warning channels enabled and follow local authorities. Provider coverage, terms, quotas, and attribution requirements are separate from this project's license; review each provider's current terms before distribution or commercial use.

## License

Project-authored software is licensed under the **PolyForm Noncommercial License 1.0.0**; see [LICENSE](LICENSE). It is source-available, not OSI-approved open-source software, and commercial use is not permitted by this license. Provider data and services are not covered by the project license and retain their own terms and attribution requirements.
