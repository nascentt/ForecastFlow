package org.nascentt.forecastflow

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.nascentt.forecastflow.data.SevereWeatherAlert

/** Notification delivery for new official warnings found during manual or scheduled forecast refreshes. */
object WeatherNotifications {
    private const val CHANNEL_ALERTS = "forecastflow_severe_alerts"
    private const val ALERT_PREFS = "alert_notification_state"
    private const val SEEN_IDS = "seen_alert_ids"

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Severe weather alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Official severe and extreme weather warnings in supported regions"
                enableVibration(true)
            }
        )
    }

    fun notifyNewSevereAlerts(context: Context, alerts: List<SevereWeatherAlert>) {
        if (!notificationsAllowed(context) || alerts.isEmpty()) return
        createChannels(context)
        val prefs = context.getSharedPreferences(ALERT_PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getStringSet(SEEN_IDS, emptySet()).orEmpty().toMutableSet()
        val manager = context.getSystemService(NotificationManager::class.java)
        alerts.forEach { alert ->
            if (alert.id.isBlank() || !seen.add(alert.id)) return@forEach
            val locationAndText = listOf(alert.placeName, alert.description.ifBlank { alert.instruction })
                .filter { it.isNotBlank() }.joinToString(" · ")
            val expanded = listOf(locationAndText, "Source: ${alert.source}", alert.expires?.let { "Expires: $it" })
                .filterNotNull().filter { it.isNotBlank() }.joinToString("\n")
            val notification = builder(context)
                .setContentTitle("${alert.severity.uppercase()}: ${alert.headline}")
                .setContentText(locationAndText.ifBlank { "Official severe weather warning" })
                .setStyle(Notification.BigTextStyle().bigText(expanded.ifBlank { alert.headline }))
                .setCategory(Notification.CATEGORY_ALARM)
                .setAutoCancel(true)
                .build()
            manager.notify(alert.id.hashCode(), notification)
        }
        prefs.edit().putStringSet(SEEN_IDS, seen.toList().takeLast(300).toSet()).apply()
    }

    fun cancelSevereAlerts(context: Context) {
        val prefs = context.getSharedPreferences(ALERT_PREFS, Context.MODE_PRIVATE)
        prefs.getStringSet(SEEN_IDS, emptySet()).orEmpty().forEach { id ->
            context.getSystemService(NotificationManager::class.java).cancel(id.hashCode())
        }
        prefs.edit().remove(SEEN_IDS).apply()
    }

    private fun notificationsAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun builder(context: Context): Notification.Builder {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(context, CHANNEL_ALERTS)
            else Notification.Builder(context).setPriority(Notification.PRIORITY_HIGH)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val contentIntent = PendingIntent.getActivity(
            context,
            41,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return builder.setSmallIcon(R.drawable.ic_forecast_icon).setContentIntent(contentIntent)
    }
}
