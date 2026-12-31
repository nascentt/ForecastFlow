package org.nascentt.forecastflow

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.util.TypedValue
import android.widget.RemoteViews
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.nascentt.forecastflow.data.ForecastRepository
import org.nascentt.forecastflow.data.ProviderRegistry
import org.nascentt.forecastflow.data.WeatherPlace
import org.nascentt.forecastflow.data.WeatherCodes
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Home-screen card showing the last on-device forecast cache; widget updates never fetch over the network. */
class ForecastWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        ForecastRefreshScheduler.schedule(context)
        appWidgetIds.forEach { id ->
            manager.updateAppWidget(id, responsiveViews(context, manager.getAppWidgetOptions(id), id))
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle
    ) {
        manager.updateAppWidget(appWidgetId, responsiveViews(context, newOptions, appWidgetId))
    }

    companion object {
        private const val SETTINGS = "app_settings"
        private const val WIDGET_REQUEST_CODE = 842

        /** Called after a successful in-app forecast load so placed widgets receive fresh cached data. */
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ForecastWidgetProvider::class.java))
            ids.forEach { id ->
                manager.updateAppWidget(id, responsiveViews(context, manager.getAppWidgetOptions(id), id))
            }
            val compactIds = manager.getAppWidgetIds(ComponentName(context, CompactForecastWidgetProvider::class.java))
            compactIds.forEach { id -> manager.updateAppWidget(id, buildCompactViews(context, id)) }
        }

        internal fun buildCompactViews(context: Context, appWidgetId: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_forecast_compact)
            views.setInt(R.id.widget_compact_background, "setImageAlpha", backgroundAlpha(context, appWidgetId))
            val preferences = context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
            val place = WeatherPlace(
                name = preferences.getString("place_name", "London") ?: "London",
                region = preferences.getString("place_region", "England") ?: "England",
                country = preferences.getString("place_country", "United Kingdom") ?: "United Kingdom",
                latitude = preferences.getString("place_lat", "51.5072")?.toDoubleOrNull() ?: 51.5072,
                longitude = preferences.getString("place_lon", "-0.1276")?.toDoubleOrNull() ?: -0.1276,
                timezone = preferences.getString("place_timezone", "Europe/London") ?: "Europe/London"
            )
            val provider = ProviderRegistry.byId(preferences.getString("provider", "open-meteo"))
            val current = ForecastRepository(context.applicationContext).cached(provider, place)?.current
            val fahrenheit = if (preferences.contains("fahrenheit")) {
                preferences.getBoolean("fahrenheit", false)
            } else {
                runCatching {
                    LocaleData.getMeasurementSystem(ULocale.getDefault()) == LocaleData.MeasurementSystem.US
                }.getOrDefault(false)
            }
            views.setTextViewText(R.id.widget_compact_place, place.name)
            views.setTextViewText(R.id.widget_compact_icon, current?.let { WeatherCodes.glyph(it.weatherCode) } ?: "☁")
            views.setTextViewText(
                R.id.widget_compact_temperature,
                current?.temperatureC?.let { "${temperature(it, fahrenheit)}°" } ?: "—°"
            )
            val openApp = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val click = PendingIntent.getActivity(
                context,
                WIDGET_REQUEST_CODE + 1,
                openApp,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_compact_root, click)
            return views
        }

        internal fun updateOne(context: Context, appWidgetId: Int) {
            val manager = AppWidgetManager.getInstance(context)
            val provider = manager.getAppWidgetInfo(appWidgetId)?.provider?.className
            val views = if (provider == CompactForecastWidgetProvider::class.java.name) {
                buildCompactViews(context, appWidgetId)
            } else {
                responsiveViews(context, manager.getAppWidgetOptions(appWidgetId), appWidgetId)
            }
            manager.updateAppWidget(appWidgetId, views)
        }

        private fun backgroundAlpha(context: Context, appWidgetId: Int): Int {
            val transparency = context.getSharedPreferences("widget_preferences", Context.MODE_PRIVATE)
                .getInt("transparency_$appWidgetId", 10)
                .coerceIn(0, 100)
            return 255 - (transparency * 255 / 100)
        }

        private fun responsiveViews(context: Context, options: Bundle, appWidgetId: Int): RemoteViews {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val sizes = options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                    ?.distinct()
                    ?.take(16)
                    .orEmpty()
                if (sizes.isNotEmpty()) {
                    return RemoteViews(sizes.associateWith { size ->
                        buildViews(context, size.width, size.height, appWidgetId)
                    })
                }
            }
            return buildViews(
                context,
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 120).toFloat(),
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180).toFloat(),
                appWidgetId
            )
        }

        private fun buildViews(context: Context, widthDp: Float, heightDp: Float, appWidgetId: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_forecast_card)
            views.setInt(R.id.widget_background, "setImageAlpha", backgroundAlpha(context, appWidgetId))
            val scale = minOf(sqrt(widthDp / 180f), sqrt(heightDp / 100f)).coerceIn(0.8f, 1.35f)
            views.setTextViewTextSize(R.id.widget_place, TypedValue.COMPLEX_UNIT_SP, 12f * scale)
            views.setTextViewTextSize(R.id.widget_icon, TypedValue.COMPLEX_UNIT_SP, 28f * scale)
            views.setTextViewTextSize(R.id.widget_temperature, TypedValue.COMPLEX_UNIT_SP, 32f * scale)
            views.setTextViewTextSize(R.id.widget_description, TypedValue.COMPLEX_UNIT_SP, 13f * scale)
            views.setTextViewTextSize(R.id.widget_feels, TypedValue.COMPLEX_UNIT_SP, 8f * scale)
            views.setTextViewTextSize(R.id.widget_wind, TypedValue.COMPLEX_UNIT_SP, 8f * scale)
            views.setTextViewTextSize(R.id.widget_humidity, TypedValue.COMPLEX_UNIT_SP, 8f * scale)
            listOf(
                R.id.widget_hour_1_time, R.id.widget_hour_2_time, R.id.widget_hour_3_time
            ).forEach { views.setTextViewTextSize(it, TypedValue.COMPLEX_UNIT_SP, 9f * scale) }
            listOf(
                R.id.widget_hour_1_icon, R.id.widget_hour_2_icon, R.id.widget_hour_3_icon
            ).forEach { views.setTextViewTextSize(it, TypedValue.COMPLEX_UNIT_SP, 18f * scale) }
            listOf(
                R.id.widget_hour_1_temp, R.id.widget_hour_2_temp, R.id.widget_hour_3_temp
            ).forEach { views.setTextViewTextSize(it, TypedValue.COMPLEX_UNIT_SP, 12f * scale) }
            val medium = widthDp < 300f
            views.setViewVisibility(R.id.widget_hours, android.view.View.VISIBLE)
            if (medium) {
                views.setTextViewTextSize(R.id.widget_place, TypedValue.COMPLEX_UNIT_SP, 11f * scale)
                views.setTextViewTextSize(R.id.widget_description, TypedValue.COMPLEX_UNIT_SP, 11f * scale)
            }
            val openApp = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val click = PendingIntent.getActivity(
                context,
                WIDGET_REQUEST_CODE,
                openApp,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, click)
            val preferences = context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
            val place = WeatherPlace(
                name = preferences.getString("place_name", "London") ?: "London",
                region = preferences.getString("place_region", "England") ?: "England",
                country = preferences.getString("place_country", "United Kingdom") ?: "United Kingdom",
                latitude = preferences.getString("place_lat", "51.5072")?.toDoubleOrNull() ?: 51.5072,
                longitude = preferences.getString("place_lon", "-0.1276")?.toDoubleOrNull() ?: -0.1276,
                timezone = preferences.getString("place_timezone", "Europe/London") ?: "Europe/London"
            )
            val provider = ProviderRegistry.byId(preferences.getString("provider", "open-meteo"))
            val forecast = ForecastRepository(context.applicationContext).cached(provider, place)
            val fahrenheit = if (preferences.contains("fahrenheit")) {
                preferences.getBoolean("fahrenheit", false)
            } else {
                runCatching {
                    LocaleData.getMeasurementSystem(ULocale.getDefault()) == LocaleData.MeasurementSystem.US
                }.getOrDefault(false)
            }

            views.setTextViewText(R.id.widget_place, if (widthDp < 300f) place.name else place.displayName)
            val current = forecast?.current
            views.setTextViewText(R.id.widget_icon, current?.let { WeatherCodes.glyph(it.weatherCode) } ?: "☁")
            views.setTextViewText(
                R.id.widget_temperature,
                current?.temperatureC?.let { "${temperature(it, fahrenheit)}°" } ?: "—°"
            )
            views.setTextViewText(
                R.id.widget_description,
                current?.let { WeatherCodes.description(it.weatherCode) } ?: "Open Forecast Flow to load weather"
            )
            views.setTextViewText(
                R.id.widget_feels,
                "FEELS ${current?.feelsLikeC?.let { "${temperature(it, fahrenheit)}°" } ?: "—"}"
            )
            views.setTextViewText(R.id.widget_wind, "W ${current?.windKmh?.let { "${it.roundToInt()} km/h" } ?: "—"}")
            views.setTextViewText(R.id.widget_humidity, "H ${current?.humidityPercent?.let { "$it%" } ?: "—"}")

            val zone = runCatching { ZoneId.of(place.timezone) }.getOrDefault(ZoneId.systemDefault())
            val allHours = forecast?.hourly.orEmpty()
            val nextHours = allHours.filter { it.timeMillis >= System.currentTimeMillis() }.take(3)
                .ifEmpty { allHours.take(3) }
            val hourTimeIds = listOf(R.id.widget_hour_1_time, R.id.widget_hour_2_time, R.id.widget_hour_3_time)
            val hourIconIds = listOf(R.id.widget_hour_1_icon, R.id.widget_hour_2_icon, R.id.widget_hour_3_icon)
            val hourTempIds = listOf(R.id.widget_hour_1_temp, R.id.widget_hour_2_temp, R.id.widget_hour_3_temp)
            for (index in 0..2) {
                val point = nextHours.getOrNull(index)
                views.setTextViewText(
                    hourTimeIds[index],
                    point?.let {
                        Instant.ofEpochMilli(it.timeMillis).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
                    } ?: "—"
                )
                views.setTextViewText(hourIconIds[index], point?.let { WeatherCodes.glyph(it.weatherCode) } ?: "·")
                views.setTextViewText(
                    hourTempIds[index],
                    point?.let { "${temperature(it.temperatureC, fahrenheit)}°" } ?: "—°"
                )
            }
            return views
        }

        private fun temperature(celsius: Double, fahrenheit: Boolean): Int {
            val value = if (fahrenheit) celsius * 9.0 / 5.0 + 32.0 else celsius
            return value.roundToInt()
        }
    }
}

/** Fixed-footprint 2×1 companion widget; deliberately omits secondary stats. */
class CompactForecastWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        ForecastRefreshScheduler.schedule(context)
        appWidgetIds.forEach { id ->
            manager.updateAppWidget(id, ForecastWidgetProvider.buildCompactViews(context, id))
        }
    }
}
