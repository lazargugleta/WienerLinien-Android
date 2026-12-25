package com.wienerlinien.app.alarm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.wienerlinien.app.R
import com.wienerlinien.app.departureRepository
import com.wienerlinien.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class DepartureAlarmReceiver : BroadcastReceiver() {

    companion object {
        const val CHANNEL_ID = "wienerlinien_departure_alarms"
        const val EXTRA_ID = "extra_id"
        // A receiver must finish in about 10 seconds, sound and voice included.
        private const val LIVE_CHECK_TIMEOUT_MILLIS = 4000L
        // The default Android 14 sound ends about 2.8 seconds after notify().
        private const val NOTIFICATION_SOUND_MILLIS = 3000L
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            DepartureAlarmManager.restore(context)
            return
        }
        val id = intent.getIntExtra(EXTRA_ID, 0)
        // goAsync keeps the process alive during the live check and until the clips end.
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            var speaking = false
            try {
                val saved = find(context, id) ?: return@launch
                val departures = withTimeoutOrNull(LIVE_CHECK_TIMEOUT_MILLIS) {
                    context.departureRepository.fetchDepartures(listOf(saved.rbl), forceRefresh = true).getOrNull()
                }
                // The user can cancel the reminder during the check.
                if (find(context, id) == null) return@launch
                val now = System.currentTimeMillis()
                val reminder = saved.withLiveTime(departures.orEmpty(), now)
                if (!reminder.isDue(now) && DepartureAlarmManager.schedule(context, reminder)) return@launch
                ReminderStore.remove(context, id)
                speaking = alert(context, reminder, reminder.minutesLeft(now)) { pendingResult.finish() }
            } finally {
                if (!speaking) pendingResult.finish()
            }
        }
    }

    private fun find(context: Context, id: Int) = ReminderStore.all(context).find { it.id == id }

    /** Shows the notification. Returns true if the voice follows, which calls [onSpoken] at its end. */
    private fun alert(context: Context, reminder: Reminder, minutes: Int, onSpoken: () -> Unit): Boolean {
        val line = reminder.line
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.reminder_channel),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.reminder_channel_description)
            enableVibration(true)
        }
        notificationManager.createNotificationChannel(channel)

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = context.getString(R.string.reminder_notification_title, line, reminder.destination)
        val message = if (minutes > 0) {
            context.getString(R.string.reminder_notification_text, reminder.stop, minutes)
        } else {
            context.getString(R.string.reminder_notification_text_now, reminder.stop)
        }

        val speaks = SpokenReminder.isEnabled(context) && SpokenReminder.isAvailable(context, line, minutes)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_subway)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setSubText(if (speaks) SpokenReminder.CREDIT else null)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notificationId = (System.currentTimeMillis() % 100000).toInt()
        notificationManager.notify(notificationId, notification)

        if (speaks) {
            Handler(Looper.getMainLooper()).postDelayed({
                SpokenReminder.speak(context, line, minutes, onSpoken)
            }, NOTIFICATION_SOUND_MILLIS)
        }
        return speaks
    }
}
