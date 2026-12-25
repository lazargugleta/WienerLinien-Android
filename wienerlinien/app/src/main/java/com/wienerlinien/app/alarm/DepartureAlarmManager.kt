package com.wienerlinien.app.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object DepartureAlarmManager {

    /** The fixed choices plus the walking time of the stop, as long as they are still in the future. */
    internal fun reminderOptions(countdown: Int, walkMinutes: Int = 0): List<Int> =
        (listOf(1, 3, 5, 10) + walkMinutes).filter { it in 1 until countdown }.distinct().sorted()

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
        rbl: Int,
        countdownMinutes: Int,
        departureTimePlanned: String?,
        minutesBefore: Int = 3
    ): Boolean {
        val (leadTime, _) = computeLeadAndDelayMinutes(countdownMinutes, minutesBefore)
        val departureMillis = System.currentTimeMillis() + countdownMinutes * 60_000L
        return schedule(
            context,
            Reminder(
                id = reminderKey(lineName, destination, stopName, departureTimePlanned, departureMillis),
                line = lineName,
                destination = destination,
                stop = stopName,
                rbl = rbl,
                plannedTime = departureTimePlanned,
                departureMillis = departureMillis,
                minutesBefore = leadTime
            )
        )
    }

    /** Sets the next wake-up of [reminder] and saves it. */
    fun schedule(context: Context, reminder: Reminder): Boolean {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        // Before Android 12, a sleeping phone allows one such alarm in 9 minutes. The alert needs it.
        val checkEarly = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val wakeAt = reminder.nextWakeMillis(System.currentTimeMillis(), checkEarly)
        val scheduled = setAlarm(context, alarmManager, wakeAt, pendingIntent(context, reminder.id))
        if (scheduled) ReminderStore.save(context, reminder)
        return scheduled
    }

    fun cancel(context: Context, reminder: Reminder) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        alarmManager?.cancel(pendingIntent(context, reminder.id))
        ReminderStore.remove(context, reminder.id)
    }

    /** Sets all reminders again after a restart or an update, and drops the ones that are over. */
    fun restore(context: Context) {
        val upcoming = ReminderStore.upcoming(context)
        ReminderStore.all(context).forEach { if (it in upcoming) schedule(context, it) else cancel(context, it) }
    }

    private fun pendingIntent(context: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        id,
        Intent(context, DepartureAlarmReceiver::class.java).putExtra(DepartureAlarmReceiver.EXTRA_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun setAlarm(context: Context, alarmManager: AlarmManager, atMillis: Long, intent: PendingIntent): Boolean {
        if (exactAlarmsAllowed(context)) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, intent)
                return true
            } catch (_: SecurityException) {
                // The permission was taken away: use the inexact alarm.
            }
        }
        return try {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
