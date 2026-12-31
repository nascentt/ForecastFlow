package org.nascentt.forecastflow

import android.app.Activity
import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.nascentt.forecastflow.data.DailyForecast
import org.nascentt.forecastflow.data.ForecastProvider
import org.nascentt.forecastflow.data.ForecastRepository
import org.nascentt.forecastflow.data.ForecastSnapshot
import org.nascentt.forecastflow.data.ProviderRegistry
import org.nascentt.forecastflow.data.SevereAlertRepository
import org.nascentt.forecastflow.WeatherNotifications
import org.nascentt.forecastflow.data.WeatherCodes
import org.nascentt.forecastflow.data.WeatherPlace
import org.nascentt.forecastflow.data.WeatherPoint
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val repository by lazy { ForecastRepository(applicationContext) }
    private val alertRepository by lazy { SevereAlertRepository() }
    private val preferences by lazy { getSharedPreferences("app_settings", MODE_PRIVATE) }

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var forecastContent: LinearLayout
    private var activeProvider: ForecastProvider = ProviderRegistry.byId(null)
    private var selectedPlace: WeatherPlace = WeatherPlace("London", "England", "United Kingdom", 51.5072, -0.1276, "Europe/London")
    private var useFahrenheit = false
    private var requestToken = 0
    private var pullStartY = 0f
    private var pullStartedAtTop = false
    private lateinit var pullIndicator: LinearLayout
    private lateinit var pullArrow: TextView
    private lateinit var pullHint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(13, 22, 38)
        window.navigationBarColor = Color.rgb(13, 22, 38)
        window.decorView.systemUiVisibility = 0
        restoreSettings()
        ForecastRefreshScheduler.schedule(applicationContext)
        buildScreen()
        loadForecast()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SETTINGS_REQUEST && resultCode == RESULT_OK) {
            restoreSettings()
            ForecastRefreshScheduler.schedule(applicationContext)
            loadForecast(forceRefresh = true)
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun restoreSettings() {
        selectedPlace = WeatherPlace(
            name = preferences.getString("place_name", "London") ?: "London",
            region = preferences.getString("place_region", "England") ?: "England",
            country = preferences.getString("place_country", "United Kingdom") ?: "United Kingdom",
            latitude = preferences.getString("place_lat", "51.5072")?.toDoubleOrNull() ?: 51.5072,
            longitude = preferences.getString("place_lon", "-0.1276")?.toDoubleOrNull() ?: -0.1276,
            timezone = preferences.getString("place_timezone", "Europe/London") ?: "Europe/London"
        )
        useFahrenheit = if (preferences.contains("fahrenheit")) {
            preferences.getBoolean("fahrenheit", false)
        } else {
            systemPrefersFahrenheit()
        }
        activeProvider = ProviderRegistry.byId(preferences.getString("provider", "open-meteo"))
    }

    /** Use the system's regional measurement convention only until the user chooses manually. */
    private fun systemPrefersFahrenheit(): Boolean = runCatching {
        LocaleData.getMeasurementSystem(ULocale.getDefault()) == LocaleData.MeasurementSystem.US
    }.getOrDefault(false)

    private fun buildScreen() {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(16, 27, 47), Color.rgb(10, 17, 31), Color.rgb(12, 20, 35))
            )
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(28))
        }
        scroll.addView(page, android.widget.FrameLayout.LayoutParams(-1, -2))
        pullIndicator = row().apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(Color.rgb(36, 54, 78), dp(14))
            visibility = View.GONE
            alpha = 0f
        }
        pullArrow = label("↓", 20, ACCENT, true).apply { gravity = Gravity.CENTER }
        pullHint = label("Pull to refresh", 13, WHITE, true).apply { gravity = Gravity.CENTER_VERTICAL }
        pullIndicator.addView(pullArrow, LinearLayout.LayoutParams(dp(30), dp(44)))
        pullIndicator.addView(pullHint, LinearLayout.LayoutParams(-2, dp(44)))
        page.addView(pullIndicator, 0, LinearLayout.LayoutParams(-1, dp(44)).apply {
            topMargin = dp(26)
            bottomMargin = dp(8)
        })
        scroll.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    pullStartY = event.y
                    pullStartedAtTop = scroll.scrollY == 0
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val pulledDown = event.y - pullStartY
                    if (pullStartedAtTop && scroll.scrollY == 0 && pulledDown >= dp(24)) {
                        showPullIndicator(pulledDown)
                    } else if (pullIndicator.visibility == View.VISIBLE) {
                        hidePullIndicator()
                    }
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val shouldRefresh = pullStartedAtTop && scroll.scrollY == 0 && event.y - pullStartY >= dp(110)
                    hidePullIndicator()
                    if (shouldRefresh) requestPullRefresh()
                }
                android.view.MotionEvent.ACTION_CANCEL -> hidePullIndicator()
            }
            false
        }
        setContentView(scroll)

        val topLine = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val titleStack = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleStack.addView(label("Forecast Flow", 24, WHITE, true))
        topLine.addView(titleStack, LinearLayout.LayoutParams(0, -2, 1f))
        val menuButton = label("☰", 25, WHITE, true).apply {
            gravity = Gravity.CENTER
            contentDescription = "Menu"
            isClickable = true
            isFocusable = true
            setOnClickListener { anchor ->
                PopupMenu(this@MainActivity, anchor).apply {
                    menu.add("Settings").setOnMenuItemClickListener {
                        startActivityForResult(Intent(this@MainActivity, SettingsActivity::class.java), SETTINGS_REQUEST)
                        true
                    }
                    show()
                }
            }
        }
        topLine.addView(menuButton, LinearLayout.LayoutParams(dp(48), dp(44)))
        page.addView(topLine)

        val refreshRow = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(12))
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            visibility = View.GONE
        }
        refreshRow.addView(progress, LinearLayout.LayoutParams(dp(28), dp(28)))
        status = label("", 12, SUBTLE, false).apply { setPadding(dp(8), 0, 0, 0) }
        refreshRow.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(refreshRow)

        forecastContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(forecastContent)
        page.addView(label("Forecast Flow is an independent project. Official severe alerts are refresh-triggered and do not replace emergency services.", 11, SUBTLE, false).apply {
            setPadding(dp(3), dp(22), dp(3), 0)
        })
    }

    private fun showPullIndicator(pullDistance: Float) {
        if (!::pullIndicator.isInitialized) return
        if (pullIndicator.visibility != View.VISIBLE) {
            pullIndicator.animate().cancel()
            pullIndicator.visibility = View.VISIBLE
            pullIndicator.alpha = 1f
            pullIndicator.scaleX = 1f
            pullIndicator.scaleY = 1f
        }
        // Follow the finger with resistance, stretching a little farther as the pull builds.
        val threshold = dp(110).toFloat()
        val progress = (pullDistance / threshold).coerceIn(0f, 1f)
        pullIndicator.translationY = pullDistance * 0.38f
        pullIndicator.scaleY = 1f + progress * 0.16f
        pullIndicator.scaleX = 1f + progress * 0.025f
        pullArrow.rotation = progress * 180f
        pullHint.text = "Pull to refresh"
    }

    private fun hidePullIndicator() {
        if (!::pullIndicator.isInitialized || pullIndicator.visibility != View.VISIBLE) return
        pullIndicator.animate().cancel()
        pullIndicator.animate()
            .alpha(0f)
            .translationY(-dp(10).toFloat())
            .scaleY(0.82f)
            .scaleX(0.96f)
            .setDuration(320)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.35f))
            .withEndAction {
                pullIndicator.visibility = View.GONE
                pullIndicator.translationY = 0f
                pullIndicator.scaleX = 1f
                pullIndicator.scaleY = 1f
            }
            .start()
        pullArrow.animate().cancel()
        pullArrow.animate().rotation(0f).setDuration(260).start()
    }

    private fun requestPullRefresh() {
        val now = System.currentTimeMillis()
        val lastPull = preferences.getLong("last_pull_refresh", 0L)
        if (lastPull > 0L && now - lastPull < PULL_REFRESH_COOLDOWN_MS) return
        preferences.edit().putLong("last_pull_refresh", now).apply()
        loadForecast("Refreshing forecast…", forceRefresh = true)
    }

    private fun loadForecast(loadingMessage: String? = null, forceRefresh: Boolean = false) {
        if (!::forecastContent.isInitialized) return
        val provider = activeProvider
        val place = selectedPlace
        val token = ++requestToken
        setLoading(loadingMessage ?: "Loading ${provider.source.name} for ${place.name}…")
        worker.execute {
            try {
                val intervalMillis = preferences.getInt("refresh_interval_minutes", 30) * 60_000L
                val forecast = repository.load(provider, place, intervalMillis, forceRefresh)
                main.post {
                    if (token != requestToken || isFinishing) return@post
                    setLoading(null)
                    renderForecast(forecast)
                }
                if (preferences.getBoolean("severe_alerts", false)) {
                    runCatching {
                        alertRepository.activeFor(
                            place,
                            preferences.getString("severe_alert_provider", "auto") ?: "auto"
                        )
                    }.onSuccess { alerts -> WeatherNotifications.notifyNewSevereAlerts(applicationContext, alerts) }
                }
            } catch (error: Exception) {
                main.post {
                    if (token != requestToken || isFinishing) return@post
                    setLoading(null)
                    status.text = error.localizedMessage?.takeIf { it.isNotBlank() } ?: "Forecast service unavailable"
                    status.setTextColor(Color.rgb(255, 176, 165))
                    Toast.makeText(this, "Could not load this forecast", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderForecast(forecast: ForecastSnapshot) {
        forecastContent.removeAllViews()
        val zone = runCatching { ZoneId.of(forecast.place.timezone) }.getOrDefault(ZoneId.systemDefault())
        val current = forecast.current
        val hero = card(Color.rgb(29, 45, 67)).apply { setPadding(dp(19), dp(17), dp(19), dp(18)) }
        val heroHeader = row().apply { gravity = Gravity.CENTER_VERTICAL }
        heroHeader.addView(label(forecast.place.displayName, 15, WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        heroHeader.addView(label("NOW", 10, ACCENT, true).apply { letterSpacing = 0.13f })
        hero.addView(heroHeader)
        hero.addView(label("CURRENT CONDITIONS", 10, SUBTLE, true).apply { letterSpacing = 0.12f; setPadding(0, dp(16), 0, dp(2)) })
        val conditions = row().apply { gravity = Gravity.CENTER_VERTICAL }
        conditions.addView(label(WeatherCodes.glyph(current.weatherCode), 56, ACCENT, false), LinearLayout.LayoutParams(dp(76), dp(78)))
        conditions.addView(label("${formatTemperature(current.temperatureC)}°", 62, WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        hero.addView(conditions)
        hero.addView(label(WeatherCodes.description(current.weatherCode), 20, WHITE, true).apply { setPadding(dp(4), 0, 0, dp(13)) })
        val details = row().apply {
            background = rounded(Color.rgb(36, 54, 78), dp(12))
            setPadding(dp(11), dp(12), dp(11), dp(12))
        }
        details.addView(detailCell("FEELS LIKE", current.feelsLikeC?.let { "${formatTemperature(it)}°" } ?: "—"), LinearLayout.LayoutParams(0, -2, 1f))
        details.addView(detailCell("WIND", current.windKmh?.let { "${it.roundToInt()} km/h" } ?: "—"), LinearLayout.LayoutParams(0, -2, 1f))
        details.addView(detailCell("HUMIDITY", current.humidityPercent?.let { "$it%" } ?: "—"), LinearLayout.LayoutParams(0, -2, 1f))
        hero.addView(details)
        forecastContent.addView(hero)

        val displayedHours = forecast.hourly.take(24)
        addSectionHeader("THE HOURS AHEAD", "${displayedHours.size} forecast points")
        val hourScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val hourRow = row()
        displayedHours.forEachIndexed { index, point ->
            hourRow.addView(hourCard(point, index, zone), LinearLayout.LayoutParams(dp(90), dp(126)).apply {
                marginEnd = dp(8)
            })
        }
        hourScroll.addView(hourRow)
        forecastContent.addView(hourScroll)

        addSectionHeader("THE WEEK", "Daily outlook")
        forecast.daily.take(7).forEach { day -> forecastContent.addView(dayCard(day, zone)) }

        val stamp = Instant.ofEpochMilli(forecast.fetchedAtMillis).atZone(zone).format(DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.getDefault()))
        val cacheLabel = when {
            forecast.staleCache -> " · showing saved data (refresh failed)"
            forecast.fromCache -> " · saved forecast"
            else -> ""
        }
        val sourceLink = label("${forecast.providerName}  ·  Updated $stamp$cacheLabel\n${providerDetail(forecast.providerId)}", 11, SUBTLE, false).apply {
            setPadding(dp(3), dp(13), dp(3), dp(4))
            setOnClickListener {
                val source = ProviderRegistry.all.firstOrNull { it.source.id == forecast.providerId }?.source
                if (source != null) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(source.attributionUrl))) }
            }
        }
        forecastContent.addView(sourceLink)
        status.text = "Last refreshed · $stamp"
        status.setTextColor(SUBTLE)
        ForecastWidgetProvider.refreshAll(applicationContext)
    }

    private fun providerDetail(id: String): String = when (id) {
        "open-meteo" -> "Open-Meteo data is CC BY 4.0; free API is for non-commercial use."
        "bright-sky" -> "Forecasts use DWD open data via Bright Sky; coverage is strongest in Germany."
        else -> "Weather data supplied by the selected provider."
    }

    private fun hourCard(point: WeatherPoint, index: Int, zone: ZoneId): View {
        val time = if (index == 0) "Now" else Instant.ofEpochMilli(point.timeMillis).atZone(zone).format(DateTimeFormatter.ofPattern("ha", Locale.getDefault())).lowercase(Locale.getDefault())
        val card = card(Color.rgb(24, 38, 58)).apply { setPadding(dp(8), dp(10), dp(8), dp(9)) }
        card.addView(label(time, 11, SUBTLE, true).apply { gravity = Gravity.CENTER })
        card.addView(label(WeatherCodes.glyph(point.weatherCode), 27, ACCENT, false).apply { gravity = Gravity.CENTER; setPadding(0, dp(7), 0, dp(6)) })
        card.addView(label("${formatTemperature(point.temperatureC)}°", 16, WHITE, true).apply { gravity = Gravity.CENTER })
        val chance = point.precipitationProbability?.let { "$it% rain" }
            ?: point.precipitationMm?.takeIf { it > 0.0 }?.let { "${String.format(Locale.getDefault(), "%.1f", it)} mm" }
            ?: ""
        card.addView(label(chance, 9, SUBTLE, false).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
        return card
    }

    private fun dayCard(day: DailyForecast, zone: ZoneId): View {
        val date = runCatching { LocalDate.parse(day.date) }.getOrNull()
        val dayName = date?.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault())) ?: day.date
        val dateLabel = date?.format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())) ?: ""
        val card = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.rgb(24, 38, 58), dp(14))
            setPadding(dp(13), dp(10), dp(13), dp(10))
        }
        val dateColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dateColumn.addView(label(dayName, 14, WHITE, true))
        dateColumn.addView(label(dateLabel, 10, SUBTLE, false).apply { setPadding(0, dp(2), 0, 0) })
        card.addView(dateColumn, LinearLayout.LayoutParams(dp(55), -2))
        card.addView(label(WeatherCodes.glyph(day.weatherCode), 24, ACCENT, false).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(43), dp(38)))
        val chance = day.precipitationProbability?.let { "$it%" } ?: ""
        card.addView(label(chance, 11, SUBTLE, false).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(42), -2))
        card.addView(label("${formatTemperature(day.lowC)}°", 14, SUBTLE, true).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(label("${formatTemperature(day.highC)}°", 16, WHITE, true).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(dp(52), -2))
        return card.apply {
            val params = LinearLayout.LayoutParams(-1, -2)
            params.bottomMargin = dp(7)
            layoutParams = params
        }
    }

    private fun addSectionHeader(title: String, subtitle: String) {
        val header = row().apply {
            gravity = Gravity.BOTTOM
            setPadding(dp(2), dp(20), dp(2), dp(10))
        }
        header.addView(label(title, 13, WHITE, true).apply { letterSpacing = 0.08f }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(label(subtitle, 10, SUBTLE, false))
        forecastContent.addView(header)
    }

    private fun detailCell(title: String, value: String): View {
        val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cell.addView(label(title, 8, SUBTLE, true).apply { letterSpacing = 0.06f })
        cell.addView(label(value, 13, WHITE, true).apply { setPadding(0, dp(4), 0, 0) })
        return cell
    }

    private fun sectionLabel(text: String): TextView = label(text, 10, MUTED, true).apply {
        letterSpacing = 0.12f
        setPadding(dp(2), dp(3), 0, dp(7))
    }

    private fun row(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun label(text: String, size: Int, color: Int, bold: Boolean): TextView = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = true
    }

    private fun pillButton(text: String, action: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 12f
        isAllCaps = false
        setTextColor(Color.rgb(12, 28, 37))
        setTypeface(typeface, Typeface.BOLD)
        background = rounded(ACCENT, dp(14))
        setPadding(dp(7), 0, dp(7), 0)
        setOnClickListener { action() }
    }

    private fun card(color: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color, dp(18))
        val params = LinearLayout.LayoutParams(-1, -2)
        params.bottomMargin = dp(8)
        layoutParams = params
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun space(widthDp: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(widthDp), 1) }

    private fun setLoading(message: String?) {
        if (!::status.isInitialized) return
        progress.visibility = if (message == null) View.GONE else View.VISIBLE
        status.text = message.orEmpty()
        status.setTextColor(SUBTLE)
    }

    private fun formatTemperature(celsius: Double): Int {
        val value = if (useFahrenheit) (celsius * 9.0 / 5.0) + 32.0 else celsius
        return value.roundToInt()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val SETTINGS_REQUEST = 61
        private const val PULL_REFRESH_COOLDOWN_MS = 5 * 60 * 1000L
        private val WHITE = Color.rgb(247, 249, 253)
        private val MUTED = Color.rgb(139, 159, 184)
        private val SUBTLE = Color.rgb(166, 183, 204)
        private val ACCENT = Color.rgb(141, 226, 208)
    }
}
