package com.wienerlinien.app.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object DepartureAlarmManager {

    internal fun reminderOptions(countdown: Int) = listOf(1, 3, 5, 10).filter { it < countdown }

    internal fun computeLeadAndDelayMinutes(countdownMinutes: Int, minutesBefore: Int): Pair<Int, Int> {
        val safeCountdown = maxOf(1, countdownMinutes)
        val leadTime = minOf(maxOf(1, minutesBefore), maxOf(1, safeCountdown - 1))
        val delayMinutes = maxOf(0, safeCountdown - leadTime)
        return leadTime to delayMinutes
    }

    /**
     * Android 14 denies SCHEDULE_EXACT_ALARM by default to apps targeting SDK 33+, so exact alarms
     * are skipped unless the user granted the permission.
     */
    internal fun exactAlarmsAllowed(sdkInt: Int, permissionGranted: Boolean): Boolean =
        sdkInt < Build.VERSION_CODES.S || permissionGranted

    internal fun reminderSnackbarText(minutesBefore: Int, exact: Boolean): String =
        if (exact) {
            "⏰ Alarm set for $minutesBefore min before departure"
        } else {
            "⏰ Alarm set for $minutesBefore min before departure, but it may be late. Allow exact alarms for on-time reminders."
        }

    /**
     * Identifies a trip by its planned time, which stays the same while the countdown changes.
     * A second reminder for one trip replaces the first, and other trips keep their own reminder.
     */
    internal fun reminderKey(
        lineName: String,
        destination: String,
        stopName: String,
        departureTimePlanned: String?,
        triggerAtMillis: Long
    ): Int = java.util.Objects.hash(lineName, destination, stopName, departureTimePlanned ?: triggerAtMillis)

    fun exactAlarmsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return exactAlarmsAllowed(Build.VERSION.SDK_INT, alarmManager.canScheduleExactAlarms())
    }

    fun scheduleDepartureReminder(
        context: Context,
        lineName: String,
        destination: String,
        stopName: String,
        countdownMinutes: Int,
        departureTimePlanned: String?,
        minutesBefore: Int = 3
    ): Boolean {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false

        val (leadTime, delayMinutes) = computeLeadAndDelayMinutes(countdownMinutes, minutesBefore)
        val triggerAtMillis = System.currentTimeMillis() + (delayMinutes * 60_000L)

        val intent = Intent(context, DepartureAlarmReceiver::class.java).apply {
            putExtra(DepartureAlarmReceiver.EXTRA_LINE, lineName)
            putExtra(DepartureAlarmReceiver.EXTRA_DESTINATION, destination)
            putExtra(DepartureAlarmReceiver.EXTRA_STOP, stopName)
            putExtra(DepartureAlarmReceiver.EXTRA_MINUTES, leadTime)
        }

        val requestCode = reminderKey(lineName, destination, stopName, departureTimePlanned, triggerAtMillis)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return try {
            val permissionGranted =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alarmManager.canScheduleExactAlarms()
            if (exactAlarmsAllowed(Build.VERSION.SDK_INT, permissionGranted)) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            } else {
                // Graceful fallback on Android 12+ when exact alarm permission is not granted
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            }
            true
        } catch (_: SecurityException) {
            try {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
                true
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            false
        }
    }
}
