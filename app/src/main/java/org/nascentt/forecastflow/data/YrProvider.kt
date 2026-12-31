package org.nascentt.forecastflow.data

import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** MET Norway/Yr location forecast. Coordinates are truncated to four decimals per API policy. */
class YrProvider : ForecastProvider {
    override val source = WeatherSource(
        id = "yr",
        name = "Yr · MET Norway",
        attribution = "Weather data: MET Norway / yr.no",
        attributionUrl = "https://www.yr.no/en",
        coverageNote = "Global forecast · refresh no more often than every 3 hours",
        cacheMillis = 3 * 60 * 60 * 1000L
    )

    override fun requestUrl(place: WeatherPlace): String =
        "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=${coordinate(place.latitude)}&lon=${coordinate(place.longitude)}"

    internal fun coordinate(value: Double): String =
        BigDecimal.valueOf(value).setScale(4, RoundingMode.DOWN).toPlainString()

    override fun parse(json: String, place: WeatherPlace, fetchedAtMillis: Long): ForecastSnapshot {
        val rows = JSONObject(json).getJSONObject("properties").getJSONArray("timeseries")
        val points = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val data = row.optJSONObject("data") ?: return@mapNotNull null
            val details = data.optJSONObject("instant")?.optJSONObject("details") ?: return@mapNotNull null
            val temperature = details.optDouble("air_temperature", Double.NaN)
            if (!temperature.isFinite()) return@mapNotNull null
            val next = data.optJSONObject("next_1_hours") ?: data.optJSONObject("next_6_hours") ?: data.optJSONObject("next_12_hours")
            val symbol = next?.optJSONObject("summary")?.optString("symbol_code")
            val precipitation = next?.optJSONObject("details")?.optDouble("precipitation_amount", Double.NaN)?.takeIf { it.isFinite() }
            WeatherPoint(
                timeMillis = timestampMillis(row.optString("time"), place.timezone),
                temperatureC = temperature,
                weatherCode = WeatherCodes.fromMetNoSymbol(symbol),
                precipitationMm = precipitation
            )
        }.sortedBy { it.timeMillis }
        require(points.isNotEmpty()) { "Yr returned no usable forecast points." }

        val zone = runCatching { ZoneId.of(place.timezone) }.getOrDefault(ZoneOffset.UTC)
        val now = System.currentTimeMillis()
        val hourly = points.filter { it.timeMillis >= now - 60 * 60 * 1000L }.take(48).ifEmpty { points.take(24) }
        val daily = points.groupBy { Instant.ofEpochMilli(it.timeMillis).atZone(zone).toLocalDate().toString() }
            .entries.sortedBy { it.key }.take(7).map { (date, dayPoints) ->
                DailyForecast(
                    date = date,
                    lowC = dayPoints.minOf { it.temperatureC },
                    highC = dayPoints.maxOf { it.temperatureC },
                    weatherCode = dayPoints[dayPoints.size / 2].weatherCode
                )
            }
        val current = points.minByOrNull { kotlin.math.abs(it.timeMillis - now) } ?: points.first()
        val currentRow = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .minByOrNull { row -> runCatching { kotlin.math.abs(timestampMillis(row.optString("time"), place.timezone) - now) }.getOrDefault(Long.MAX_VALUE) }
        val details = currentRow?.optJSONObject("data")?.optJSONObject("instant")?.optJSONObject("details")

        return ForecastSnapshot(
            providerId = source.id,
            providerName = source.name,
            place = place,
            current = CurrentConditions(
                timeMillis = current.timeMillis,
                temperatureC = current.temperatureC,
                feelsLikeC = null,
                humidityPercent = details?.optDouble("relative_humidity", Double.NaN)?.takeIf { it.isFinite() }?.toInt(),
                windKmh = details?.optDouble("wind_speed", Double.NaN)?.takeIf { it.isFinite() }?.times(3.6),
                weatherCode = current.weatherCode,
                precipitationMm = current.precipitationMm
            ),
            hourly = hourly,
            daily = daily,
            fetchedAtMillis = fetchedAtMillis
        )
    }
}
