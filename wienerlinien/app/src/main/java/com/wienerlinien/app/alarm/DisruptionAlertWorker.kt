package com.wienerlinien.app.alarm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.wienerlinien.app.R
import com.wienerlinien.app.departureRepository
import com.wienerlinien.app.model.TrafficInfoItem
import com.wienerlinien.app.model.disruptionAlerts
import com.wienerlinien.app.model.incidentKey
import com.wienerlinien.app.ui.MainActivity
import java.util.concurrent.TimeUnit

/** Checks for disruptions on the lines of the saved stops and notifies once per incident. Off by default. */
class DisruptionAlertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return Result.success()

        val repository = context.departureRepository
        // The next run is at most 15 minutes away, so a failed request needs no retry
        val items = repository.fetchDisruptions().getOrNull()?.takeIf { it.isNotEmpty() } ?: return Result.success()
        val alerts = disruptionAlerts(items, repository.getAllStopsOnce()).associateBy { it.incidentKey }
        if (isStopped || !isEnabled(context)) return Result.success()

        val known = prefs(context).getStringSet(KEY_NOTIFIED, null).orEmpty()
        (known - alerts.keys).forEach { manager.cancel(it, NOTIFICATION_ID) }
        createChannel(context, manager)
        (alerts - known).forEach { (key, item) -> manager.notify(key, NOTIFICATION_ID, notification(context, item)) }
        prefs(context).edit().putStringSet(KEY_NOTIFIED, alerts.keys.toSet()).apply()
        return Result.success()
    }

    private fun createChannel(context: Context, manager: NotificationManager) {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.disruption_alerts),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = context.getString(R.string.disruption_alerts_description) }
        )
    }

    private fun notification(context: Context, item: TrafficInfoItem) =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_subway)
            .setContentTitle(item.title ?: context.getString(R.string.alert_default_title))
            .setContentText(item.description)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.description))
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    companion object {
        private const val WORK_NAME = "disruption_alert_work"
        private const val CHANNEL_ID = "wienerlinien_disruptions"
        private const val NOTIFICATION_ID = 1
        private const val KEY_ENABLED = "enabled"
        private const val KEY_NOTIFIED = "notified"

        private fun prefs(context: Context) =
            context.getSharedPreferences("wienerlinien_disruption_alerts", Context.MODE_PRIVATE)

        fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

        fun setEnabled(context: Context, enabled: Boolean) {
            prefs(context).edit().clear().putBoolean(KEY_ENABLED, enabled).apply()
            if (enabled) schedule(context) else WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }

        /** Starts the check every 15 minutes, the shortest interval of WorkManager. Does nothing when off. */
        fun schedule(context: Context) {
            if (!isEnabled(context)) return
            val request = PeriodicWorkRequestBuilder<DisruptionAlertWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
