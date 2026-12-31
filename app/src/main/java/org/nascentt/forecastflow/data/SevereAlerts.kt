package org.nascentt.forecastflow.data

import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.time.Instant
import java.util.Locale

/** Current official warning for a saved forecast place. */
data class SevereWeatherAlert(
    val id: String,
    val placeName: String,
    val headline: String,
    val severity: String,
    val description: String,
    val instruction: String,
    val source: String,
    val expires: String?
)

class SevereAlertRepository {
    fun activeFor(place: WeatherPlace, providerId: String = "auto"): List<SevereWeatherAlert> =
        when (SevereAlertProviderSelection.resolve(place.country, providerId)) {
            "meteoalarm" -> meteoAlarm(place)
            "weather-gov" -> weatherGov(place)
            else -> emptyList()
        }

    private fun meteoAlarm(place: WeatherPlace): List<SevereWeatherAlert> {
        val country = MeteoAlarmFeed.slugFor(place.country) ?: return emptyList()
        val feed = "https://feeds.meteoalarm.org/feeds/meteoalarm-legacy-atom-$country"
        val xml = HttpJson.get(
            feed,
            userAgent = "ForecastFlow/0.1 (Android; package=org.nascentt.forecastflow)",
            accept = "application/atom+xml, application/xml;q=0.9"
        )
        return MeteoAlarmFeed.parse(xml, place)
    }

    private fun weatherGov(place: WeatherPlace): List<SevereWeatherAlert> {
        val url = "https://api.weather.gov/alerts/active?point=${place.latitude},${place.longitude}"
        val userAgent = "ForecastFlow/0.1 (Android; package=org.nascentt.forecastflow)"
        val features = JSONObject(HttpJson.get(url, userAgent, "application/geo+json"))
            .optJSONArray("features") ?: return emptyList()
        return (0 until features.length()).mapNotNull { index ->
            val feature = features.optJSONObject(index) ?: return@mapNotNull null
            val properties = feature.optJSONObject("properties") ?: return@mapNotNull null
            val severity = properties.optString("severity").lowercase(Locale.ROOT)
            if (severity !in setOf("severe", "extreme") || properties.optString("status") != "Actual") return@mapNotNull null
            SevereWeatherAlert(
                id = properties.optString("id").ifBlank { feature.optString("id").ifBlank { properties.optString("@id") } },
                placeName = place.name,
                headline = properties.optString("headline").ifBlank { properties.optString("event", "Severe weather alert") },
                severity = severity,
                description = properties.optString("description"),
                instruction = properties.optString("instruction"),
                source = "U.S. National Weather Service",
                expires = properties.optString("expires").takeIf(String::isNotBlank)
            )
        }
    }
}

/** Auto uses NWS in the U.S., MeteoAlarm where a public country feed exists, otherwise none. */
internal object SevereAlertProviderSelection {
    fun resolve(country: String, requested: String): String {
        val normalized = country.trim().lowercase(Locale.ROOT)
        val unitedStates = normalized.contains("united states") || normalized == "usa" || normalized == "us"
        return when (requested.lowercase(Locale.ROOT)) {
            "meteoalarm" -> if (MeteoAlarmFeed.slugFor(country) != null) "meteoalarm" else "none"
            "weather-gov" -> if (unitedStates) "weather-gov" else "none"
            else -> when {
                unitedStates -> "weather-gov"
                MeteoAlarmFeed.slugFor(country) != null -> "meteoalarm"
                else -> "none"
            }
        }
    }
}

/** Public country Atom feeds; this app does not use MeteoAlarm's protected EDR locations API. */
internal object MeteoAlarmFeed {
    private val countrySlugs = mapOf(
        "austria" to "austria", "belgium" to "belgium", "croatia" to "croatia", "cyprus" to "cyprus",
        "czech republic" to "czech-republic", "czechia" to "czech-republic", "denmark" to "denmark",
        "estonia" to "estonia", "finland" to "finland", "france" to "france", "germany" to "germany",
        "deutschland" to "germany", "greece" to "greece", "hungary" to "hungary", "iceland" to "iceland",
        "ireland" to "ireland", "italy" to "italy", "latvia" to "latvia", "lithuania" to "lithuania",
        "luxembourg" to "luxembourg", "malta" to "malta", "montenegro" to "montenegro",
        "netherlands" to "netherlands", "the netherlands" to "netherlands", "norway" to "norway",
        "poland" to "poland", "portugal" to "portugal", "serbia" to "serbia",
        "north macedonia" to "north-macedonia", "romania" to "romania", "slovakia" to "slovakia",
        "slovenia" to "slovenia", "spain" to "spain", "sweden" to "sweden", "switzerland" to "switzerland",
        "united kingdom" to "united-kingdom", "uk" to "united-kingdom", "great britain" to "united-kingdom"
    )

    fun slugFor(country: String): String? = countrySlugs[country.trim().lowercase(Locale.ROOT)]

    fun parse(xml: String, place: WeatherPlace): List<SevereWeatherAlert> {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        val entries = mutableListOf<FeedEntry>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && localName(parser.name) == "entry") {
                readEntry(parser)?.let(entries::add)
            }
        }
        val now = System.currentTimeMillis()
        return entries.mapNotNull { entry ->
            val expiresAt = entry.expires?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
            val severity = entry.severity.lowercase(Locale.ROOT)
            if (!entry.actual || expiresAt?.let { it <= now } == true || !entry.matches(place)) return@mapNotNull null
            if (severity !in setOf("minor", "moderate", "severe", "extreme")) return@mapNotNull null
            SevereWeatherAlert(
                id = entry.id.ifBlank { "meteoalarm-${entry.area}-${entry.headline}" },
                placeName = entry.area.ifBlank { place.name },
                headline = entry.headline.ifBlank { entry.event.ifBlank { "Weather warning" } },
                severity = severity,
                description = entry.event,
                instruction = "",
                source = "MeteoAlarm / European national weather services",
                expires = entry.expires
            )
        }
    }

    private fun readEntry(parser: XmlPullParser): FeedEntry? {
        val entry = FeedEntry()
        val depth = parser.depth
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.END_TAG && parser.depth == depth && localName(parser.name) == "entry") break
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (localName(parser.name)) {
                "areaDesc" -> entry.area = parser.nextText()
                "event" -> entry.event = parser.nextText()
                "severity" -> entry.severity = parser.nextText()
                "expires" -> entry.expires = parser.nextText()
                "identifier" -> entry.id = parser.nextText()
                "status" -> entry.actual = parser.nextText().equals("Actual", ignoreCase = true)
                "polygon" -> entry.polygon = parser.nextText()
                "title" -> entry.headline = parser.nextText()
            }
        }
        return entry.takeIf { it.area.isNotBlank() || it.headline.isNotBlank() }
    }

    private fun localName(name: String): String = name.substringAfter(':')

    private class FeedEntry {
        var id = ""
        var area = ""
        var event = ""
        var severity = ""
        var expires: String? = null
        var headline = ""
        var polygon: String? = null
        var actual = true

        fun matches(place: WeatherPlace): Boolean {
            val points = polygon.orEmpty().trim().split(Regex("\\s+")).mapNotNull { coordinate ->
                val pair = coordinate.split(',')
                if (pair.size < 2) null else runCatching { pair[0].toDouble() to pair[1].toDouble() }.getOrNull()
            }
            if (points.size >= 3 && containsPoint(points, place.latitude, place.longitude)) return true
            val normalizedArea = area.lowercase(Locale.ROOT)
            return listOf(place.name, place.region).any { term ->
                term.isNotBlank() && term.length >= 3 && normalizedArea.contains(term.lowercase(Locale.ROOT))
            }
        }
    }

    private fun containsPoint(points: List<Pair<Double, Double>>, latitude: Double, longitude: Double): Boolean {
        var inside = false
        var previous = points.lastIndex
        for (index in points.indices) {
            val (latA, lonA) = points[index]
            val (latB, lonB) = points[previous]
            if ((lonA > longitude) != (lonB > longitude) &&
                latitude < (latB - latA) * (longitude - lonA) / (lonB - lonA) + latA) inside = !inside
            previous = index
        }
        return inside
    }
}
