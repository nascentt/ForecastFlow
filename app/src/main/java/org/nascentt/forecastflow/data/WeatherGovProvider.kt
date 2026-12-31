package org.nascentt.forecastflow.data

import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** U.S. National Weather Service forecast. The Weather.gov API only covers U.S. locations. */
class WeatherGovProvider : ForecastProvider {
    override val source = WeatherSource(
        id = "weather-gov",
        name = "Weather.gov · NWS",
        attribution = "Forecasts: NOAA / National Weather Service",
        attributionUrl = "https://www.weather.gov/",
        coverageNote = "United States locations only",
        cacheMillis = 60 * 60 * 1000L
    )

    override fun requestUrl(place: WeatherPlace): String =
        "https://api.weather.gov/points/${String.format(Locale.US, "%.4f,%.4f", place.latitude, place.longitude)}"

    override fun fetch(place: WeatherPlace): String {
        val country = place.country.trim().lowercase(Locale.ROOT)
        if (country.isNotBlank() && country !in setOf("us", "usa", "united states", "united states of america")) {
            throw IOException("Weather.gov only provides forecasts for U.S. locations.")
        }
        val userAgent = "ForecastFlow/0.1 (Android; package=org.nascentt.forecastflow)"
        val point = JSONObject(HttpJson.get(requestUrl(place), userAgent, "application/geo+json"))
        val properties = point.optJSONObject("properties") ?: throw IOException("Weather.gov returned no grid information for this location.")
        val hourlyUrl = properties.optString("forecastHourly")
        val dailyUrl = properties.optString("forecast")
        if (hourlyUrl.isBlank() || dailyUrl.isBlank()) throw IOException("Weather.gov has no forecast coverage for this location.")
        return JSONObject()
            .put("hourly", JSONObject(HttpJson.get(hourlyUrl, userAgent, "application/geo+json")))
            .put("daily", JSONObject(HttpJson.get(dailyUrl, userAgent, "application/geo+json")))
            .toString()
    }

    override fun parse(json: String, place: WeatherPlace, fetchedAtMillis: Long): ForecastSnapshot {
        val root = JSONObject(json)
        val hourlyRows = root.getJSONObject("hourly").getJSONObject("properties").getJSONArray("periods")
        val dailyRows = root.getJSONObject("daily").getJSONObject("properties").getJSONArray("periods")
        val zone = runCatching { ZoneId.of(place.timezone) }.getOrDefault(ZoneOffset.UTC)
        val hours = (0 until hourlyRows.length()).mapNotNull { index ->
            val row = hourlyRows.optJSONObject(index) ?: return@mapNotNull null
            val temperature = celsius(row.optDouble("temperature", Double.NaN), row.optString("temperatureUnit")) ?: return@mapNotNull null
            val time = runCatching { Instant.parse(row.optString("startTime")).toEpochMilli() }.getOrNull() ?: return@mapNotNull null
            WeatherPoint(
                timeMillis = time,
                temperatureC = temperature,
                weatherCode = WeatherCodes.fromNwsForecast(row.optString("shortForecast")),
                precipitationProbability = row.optJSONObject("probabilityOfPrecipitation")
                    ?.optDouble("value", Double.NaN)?.takeIf { it.isFinite() }?.toInt()
            )
        }.sortedBy { it.timeMillis }
        require(hours.isNotEmpty()) { "Weather.gov returned no usable hourly forecast periods." }

        val now = System.currentTimeMillis()
        val current = hours.minByOrNull { kotlin.math.abs(it.timeMillis - now) } ?: hours.first()
        val currentRow = (0 until hourlyRows.length()).mapNotNull { hourlyRows.optJSONObject(it) }
            .minByOrNull { row -> runCatching { kotlin.math.abs(Instant.parse(row.optString("startTime")).toEpochMilli() - now) }.getOrDefault(Long.MAX_VALUE) }
        val dailyPeriods = (0 until dailyRows.length()).mapNotNull { dailyRows.optJSONObject(it) }
            .mapNotNull { row ->
                val start = runCatching { Instant.parse(row.optString("startTime")) }.getOrNull() ?: return@mapNotNull null
                val temp = celsius(row.optDouble("temperature", Double.NaN), row.optString("temperatureUnit")) ?: return@mapNotNull null
                val rain = row.optJSONObject("probabilityOfPrecipitation")?.optDouble("value", Double.NaN)
                    ?.takeIf { it.isFinite() }?.toInt()
                Triple(start.atZone(zone).toLocalDate().toString(), row.optBoolean("isDaytime"), DailyPeriod(temp, WeatherCodes.fromNwsForecast(row.optString("shortForecast")), rain))
            }
        val days = dailyPeriods.groupBy { it.first }.entries.sortedBy { it.key }.take(7).map { (date, rows) ->
            val day = rows.filter { it.second }.map { it.third }
            val night = rows.filter { !it.second }.map { it.third }
            val all = rows.map { it.third }
            DailyForecast(
                date = date,
                lowC = (night.ifEmpty { all }).minOf { it.temperatureC },
                highC = (day.ifEmpty { all }).maxOf { it.temperatureC },
                weatherCode = (day.ifEmpty { all }).first().weatherCode,
                precipitationProbability = all.mapNotNull { it.precipitationProbability }.maxOrNull()
            )
        }
        val humidity = currentRow?.optJSONObject("relativeHumidity")?.optDouble("value", Double.NaN)
            ?.takeIf { it.isFinite() }?.toInt()
        val windKmh = currentRow?.optString("windSpeed")?.let(::windSpeedKmh)

        return ForecastSnapshot(
            providerId = source.id,
            providerName = source.name,
            place = place,
            current = CurrentConditions(current.timeMillis, current.temperatureC, null, humidity, windKmh, current.weatherCode),
            hourly = hours.take(48),
            daily = days,
            fetchedAtMillis = fetchedAtMillis
        )
    }

    internal fun celsius(value: Double, unit: String): Double? {
        if (!value.isFinite()) return null
        return when (unit.uppercase(Locale.ROOT)) {
            "F" -> (value - 32.0) * 5.0 / 9.0
            "C" -> value
            else -> null
        }
    }

    internal fun windSpeedKmh(value: String): Double? {
        val numbers = Regex("\\d+(?:\\.\\d+)?").findAll(value).mapNotNull { it.value.toDoubleOrNull() }.toList()
        if (numbers.isEmpty()) return null
        val speed = if (numbers.size > 1) (numbers.first() + numbers.last()) / 2.0 else numbers.first()
        val unit = value.lowercase(Locale.ROOT)
        return when {
            "mph" in unit -> speed * 1.609344
            "kt" in unit || "knot" in unit -> speed * 1.852
            else -> speed
        }
    }

    private data class DailyPeriod(val temperatureC: Double, val weatherCode: Int, val precipitationProbability: Int?)
}
