package org.nascentt.forecastflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.os.Handler
import android.os.Looper
import org.nascentt.forecastflow.data.ForecastRepository
import org.nascentt.forecastflow.data.WeatherPlace
import java.util.concurrent.Executors
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.nascentt.forecastflow.data.ProviderRegistry
import kotlin.math.roundToInt

/** Standalone preferences UI; main-forecast controls stay focused on place and refresh. */
class SettingsActivity : Activity() {
    private val preferences by lazy { getSharedPreferences("app_settings", MODE_PRIVATE) }
    private val repository by lazy { ForecastRepository(applicationContext) }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private var alertSwitch: Switch? = null
    private var pendingAlertEnable = false
    private var changed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BACKGROUND
        window.navigationBarColor = BACKGROUND
        window.decorView.systemUiVisibility = 0
        buildScreen()
    }

    override fun onBackPressed() {
        finishSettings()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != NOTIFICATION_PERMISSION_REQUEST || !pendingAlertEnable) return
        pendingAlertEnable = false
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            preferences.edit().putBoolean("severe_alerts", true).apply()
            changed = true
            Toast.makeText(this, "Official warnings will be checked during background and manual refreshes.", Toast.LENGTH_LONG).show()
        } else {
            alertSwitch?.isChecked = false
            Toast.makeText(this, "Notification permission is needed for severe-weather alerts.", Toast.LENGTH_LONG).show()
        }
    }

    private fun buildScreen() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(38), dp(20), dp(34))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(16, 27, 47), Color.rgb(10, 17, 31), Color.rgb(12, 20, 35))
            )
        }
        val toolbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = label("‹", 34, WHITE, false).apply {
            gravity = Gravity.CENTER
            contentDescription = "Back"
            isClickable = true
            isFocusable = true
            setOnClickListener { finishSettings() }
        }
        toolbar.addView(back, LinearLayout.LayoutParams(dp(48), dp(54)))
        toolbar.addView(label("Settings", 23, WHITE, true), LinearLayout.LayoutParams(0, dp(54), 1f))
        page.addView(toolbar)

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(16))
        }
        scroll.addView(content, LinearLayout.LayoutParams(-1, -2))
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
        renderRows()
    }

    private fun renderRows() {
        content.removeAllViews()
        section("LOCATION")
        addChoice("Forecast location", savedPlace().displayName) { chooseLocation() }

        section("FORECAST")
        val provider = ProviderRegistry.byId(preferences.getString("provider", "open-meteo"))
        addChoice("Forecast source", "${provider.source.name}\n${provider.source.coverageNote}") { chooseForecastProvider() }
        val refreshMinutes = preferences.getInt("refresh_interval_minutes", DEFAULT_REFRESH_MINUTES)
        addChoice("Refresh interval", "${refreshLabel(refreshMinutes)}\nSchedules background forecast polling; Android may defer it and providers may require a longer interval. Pull to refresh checks immediately.") { chooseRefreshInterval() }
        addToggle(
            "Use Fahrenheit",
            "Temperature unit · ${if (fahrenheit()) "Fahrenheit (°F)" else "Celsius (°C)"}",
            fahrenheit()
        ) { enabled ->
            preferences.edit().putBoolean("fahrenheit", enabled).apply()
            changed = true
            renderRows()
        }

        section("SEVERE WEATHER")
        addToggle(
            "Severe weather alerts",
            "Notify about newly seen official warnings during scheduled background and manual forecast refreshes.",
            preferences.getBoolean("severe_alerts", false),
            alert = true
        ) { enabled -> setAlertsEnabled(enabled) }
        addChoice("Alert provider", alertProviderLabel()) { chooseAlertProvider() }
        content.addView(label(
            "Automatic uses the U.S. National Weather Service for U.S. places and MeteoAlarm for supported European countries. Other regions have no alert feed. NWS alerts are filtered to Severe and Extreme; MeteoAlarm includes Minor through Extreme warnings. Background checks depend on Android scheduling and network availability. Android notification permission is required on Android 13 and newer.",
            12, SUBTLE, false
        ).apply { setPadding(dp(3), dp(6), dp(3), dp(10)) })
    }

    private fun savedPlace() = WeatherPlace(
        name = preferences.getString("place_name", "London") ?: "London",
        region = preferences.getString("place_region", "England") ?: "England",
        country = preferences.getString("place_country", "United Kingdom") ?: "United Kingdom",
        latitude = preferences.getString("place_lat", "51.5072")?.toDoubleOrNull() ?: 51.5072,
        longitude = preferences.getString("place_lon", "-0.1276")?.toDoubleOrNull() ?: -0.1276,
        timezone = preferences.getString("place_timezone", "Europe/London") ?: "Europe/London"
    )

    private fun chooseLocation() {
        val input = EditText(this).apply {
            hint = "City or postal code"
            setSingleLine(true)
            setTextColor(WHITE)
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Search location")
            .setView(input)
            .setPositiveButton("Search") { _, _ ->
                val query = input.text.toString().trim()
                if (query.isBlank()) return@setPositiveButton
                Toast.makeText(this, "Searching locations…", Toast.LENGTH_SHORT).show()
                worker.execute {
                    try {
                        val results = repository.searchLocations(query)
                        main.post {
                            if (isFinishing) return@post
                            if (results.isEmpty()) {
                                Toast.makeText(this, "No matching locations found", Toast.LENGTH_SHORT).show()
                            } else {
                                AlertDialog.Builder(this)
                                    .setTitle("Choose a location")
                                    .setItems(results.map { it.displayName }.toTypedArray()) { _, index ->
                                        val place = results[index]
                                        preferences.edit()
                                            .putString("place_name", place.name)
                                            .putString("place_region", place.region)
                                            .putString("place_country", place.country)
                                            .putString("place_lat", place.latitude.toString())
                                            .putString("place_lon", place.longitude.toString())
                                            .putString("place_timezone", place.timezone)
                                            .apply()
                                        changed = true
                                        renderRows()
                                    }
                                    .setNegativeButton("Cancel", null)
                                    .show()
                            }
                        }
                    } catch (error: Exception) {
                        main.post {
                            if (!isFinishing) Toast.makeText(this, "Location search failed: ${error.localizedMessage ?: "network error"}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseRefreshInterval() {
        val minutes = intArrayOf(30, 60, 180, 360, 720)
        val labels = minutes.map(::refreshLabel).toTypedArray()
        val current = minutes.indexOf(preferences.getInt("refresh_interval_minutes", DEFAULT_REFRESH_MINUTES)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Refresh interval")
            .setSingleChoiceItems(labels, current) { dialog, index ->
                preferences.edit().putInt("refresh_interval_minutes", minutes[index]).apply()
                changed = true
                dialog.dismiss()
                renderRows()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshLabel(minutes: Int): String = when (minutes) {
        30 -> "30 minutes (default)"
        60 -> "1 hour"
        180 -> "3 hours"
        360 -> "6 hours"
        720 -> "12 hours"
        else -> "$minutes minutes"
    }

    private fun chooseForecastProvider() {
        val providers = ProviderRegistry.all
        val current = providers.indexOfFirst { it.source.id == preferences.getString("provider", "open-meteo") }.coerceAtLeast(0)
        val labels = providers.map { "${it.source.name}\n${it.source.coverageNote}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Forecast source")
            .setSingleChoiceItems(labels, current) { dialog, index ->
                preferences.edit().putString("provider", providers[index].source.id).apply()
                changed = true
                dialog.dismiss()
                renderRows()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseAlertProvider() {
        val ids = arrayOf("auto", "meteoalarm", "weather-gov")
        val labels = arrayOf(
            "Automatic for location · Europe and U.S.",
            "MeteoAlarm · Supported European countries",
            "National Weather Service · U.S. only"
        )
        val current = ids.indexOf(preferences.getString("severe_alert_provider", "auto")).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Severe alert provider")
            .setSingleChoiceItems(labels, current) { dialog, index ->
                preferences.edit().putString("severe_alert_provider", ids[index]).apply()
                changed = true
                dialog.dismiss()
                renderRows()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setAlertsEnabled(enabled: Boolean) {
        if (!enabled) {
            preferences.edit().putBoolean("severe_alerts", false).apply()
            WeatherNotifications.cancelSevereAlerts(this)
            changed = true
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingAlertEnable = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION_REQUEST)
            return
        }
        preferences.edit().putBoolean("severe_alerts", true).apply()
        WeatherNotifications.createChannels(this)
        changed = true
        Toast.makeText(this, "Warnings are checked during scheduled and manual forecast refreshes.", Toast.LENGTH_LONG).show()
    }

    private fun addChoice(title: String, summary: String, action: () -> Unit) {
        val card = card().apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
        card.addView(label(title, 16, WHITE, true))
        card.addView(label(summary, 12, SUBTLE, false).apply { setPadding(0, dp(5), 0, 0) })
        content.addView(card, itemParams())
    }

    private fun addToggle(title: String, summary: String, checked: Boolean, alert: Boolean = false, onChanged: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(PANEL, dp(14))
            setPadding(dp(15), dp(12), dp(12), dp(12))
            isClickable = true
            isFocusable = true
        }
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        text.addView(label(title, 15, WHITE, true))
        text.addView(label(summary, 12, SUBTLE, false).apply { setPadding(0, dp(4), 0, 0) })
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val toggle = Switch(this).apply { isChecked = checked }
        if (alert) alertSwitch = toggle
        toggle.setOnCheckedChangeListener { _, enabled -> onChanged(enabled) }
        row.setOnClickListener { toggle.isChecked = !toggle.isChecked }
        row.addView(toggle, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        content.addView(row, itemParams())
    }

    private fun section(title: String) {
        content.addView(label(title, 11, ACCENT, true).apply {
            letterSpacing = 0.12f
            setPadding(dp(2), dp(15), 0, dp(8))
        })
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(PANEL, dp(14))
        setPadding(dp(15), dp(14), dp(15), dp(14))
    }

    private fun itemParams() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
    private fun label(text: String, size: Int, color: Int, bold: Boolean) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = true
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun fahrenheit(): Boolean = if (preferences.contains("fahrenheit")) {
        preferences.getBoolean("fahrenheit", false)
    } else {
        runCatching {
            android.icu.util.LocaleData.getMeasurementSystem(android.icu.util.ULocale.getDefault()) ==
                android.icu.util.LocaleData.MeasurementSystem.US
        }.getOrDefault(false)
    }

    private fun alertProviderLabel(): String = when (preferences.getString("severe_alert_provider", "auto")) {
        "meteoalarm" -> "MeteoAlarm · Supported European countries"
        "weather-gov" -> "National Weather Service · U.S. only"
        else -> "Automatic · MeteoAlarm in Europe, NWS in the U.S."
    }

    private fun finishSettings() {
        setResult(if (changed) Activity.RESULT_OK else Activity.RESULT_CANCELED)
        finish()
    }

    companion object {
        private const val DEFAULT_REFRESH_MINUTES = 30
        private const val NOTIFICATION_PERMISSION_REQUEST = 720
        private val BACKGROUND = Color.rgb(12, 20, 35)
        private val PANEL = Color.rgb(29, 45, 67)
        private val WHITE = Color.rgb(247, 249, 253)
        private val SUBTLE = Color.rgb(166, 183, 204)
        private val ACCENT = Color.rgb(141, 226, 208)
    }
}
