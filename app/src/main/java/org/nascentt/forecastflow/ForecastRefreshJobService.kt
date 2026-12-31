package org.nascentt.forecastflow

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.nascentt.forecastflow.data.ForecastRepository
import org.nascentt.forecastflow.data.ProviderRegistry
import org.nascentt.forecastflow.data.SevereAlertRepository
import org.nascentt.forecastflow.data.WeatherPlace
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Schedules network-backed periodic forecast refreshes using Android's persistent JobScheduler. */
object ForecastRefreshScheduler {
    private const val JOB_ID = 41027

    fun schedule(context: Context) {
        val appContext = context.applicationContext
        val preferences = appContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val provider = ProviderRegistry.byId(preferences.getString("provider", "open-meteo"))
        val requestedMinutes = preferences.getInt("refresh_interval_minutes", 30).toLong()
        val providerMinimumMinutes = (provider.source.cacheMillis + 59_999L) / 60_000L
        val intervalMinutes = maxOf(requestedMinutes, providerMinimumMinutes, 15L)
        val intervalMillis = intervalMinutes * 60_000L
        val job = JobInfo.Builder(
            JOB_ID,
            ComponentName(appContext, ForecastRefreshJobService::class.java)
        )
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setPeriodic(intervalMillis)
            .build()
        val scheduler = appContext.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(JOB_ID)?.intervalMillis != intervalMillis) {
            scheduler.schedule(job)
        }
    }
}

/** Fetches the saved forecast periodically and notifies the widget/alert system on success. */
class ForecastRefreshJobService : JobService() {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var activeTask: Future<*>? = null

    override fun onStartJob(parameters: JobParameters): Boolean {
        activeTask = executor.submit {
            val retry = !refreshSavedForecast()
            main.post {
                jobFinished(parameters, retry)
            }
        }
        return true
    }

    override fun onStopJob(parameters: JobParameters): Boolean {
        activeTask?.cancel(true)
        return true
    }

    override fun onDestroy() {
        activeTask?.cancel(true)
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun refreshSavedForecast(): Boolean {
        val preferences = getSharedPreferences("app_settings", MODE_PRIVATE)
        val place = WeatherPlace(
            name = preferences.getString("place_name", "London") ?: "London",
            region = preferences.getString("place_region", "England") ?: "England",
            country = preferences.getString("place_country", "United Kingdom") ?: "United Kingdom",
            latitude = preferences.getString("place_lat", "51.5072")?.toDoubleOrNull() ?: 51.5072,
            longitude = preferences.getString("place_lon", "-0.1276")?.toDoubleOrNull() ?: -0.1276,
            timezone = preferences.getString("place_timezone", "Europe/London") ?: "Europe/London"
        )
        val provider = ProviderRegistry.byId(preferences.getString("provider", "open-meteo"))
        val requestedCacheMillis = preferences.getInt("refresh_interval_minutes", 30) * 60_000L

        return try {
            ForecastRepository(applicationContext).load(
                provider = provider,
                place = place,
                requestedCacheMillis = requestedCacheMillis,
                forceRefresh = true
            )
            if (preferences.getBoolean("severe_alerts", false)) {
                runCatching {
                    SevereAlertRepository().activeFor(
                        place,
                        preferences.getString("severe_alert_provider", "auto") ?: "auto"
                    )
                }.onSuccess { alerts ->
                    WeatherNotifications.notifyNewSevereAlerts(applicationContext, alerts)
                }
            }
            ForecastWidgetProvider.refreshAll(applicationContext)
            true
        } catch (_: Exception) {
            false
        }
    }
}
