package com.wienerlinien.app.alarm

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.wienerlinien.app.model.DepartureItem
import kotlin.math.roundToInt

/** One departure reminder. [plannedTime] identifies the trip, [departureMillis] follows its live time. */
data class Reminder(
    val id: Int,
    val line: String,
    val destination: String,
    val stop: String,
    val rbl: Int,
    val plannedTime: String?,
    val departureMillis: Long,
    val minutesBefore: Int
) {
    val alertMillis: Long
        get() = departureMillis - minutesBefore * MINUTE

    /** Half a minute of tolerance, because the live countdown has whole minutes only. */
    fun isDue(now: Long): Boolean = alertMillis <= now + MINUTE / 2

    fun minutesLeft(now: Long): Int = ((departureMillis - now) / MINUTE.toDouble()).roundToInt().coerceAtLeast(0)

    /** The next time to wake up: shortly before the alert to read the live time, then for the alert. */
    fun nextWakeMillis(now: Long, checkEarly: Boolean): Long {
        val check = alertMillis - CHECK_LEAD
        return if (checkEarly && check > now) check else maxOf(alertMillis, now)
    }

    fun isFor(departure: DepartureItem): Boolean = plannedTime != null &&
        departure.departureTimePlanned == plannedTime && departure.lineName == line && departure.rbl == rbl

    /** Moves the reminder to the live time of its trip. Cached or missing data changes nothing. */
    fun withLiveTime(departures: List<DepartureItem>, now: Long): Reminder {
        val trip = departures.firstOrNull { !it.isCached && isFor(it) } ?: return this
        return copy(departureMillis = now + trip.countdown * MINUTE)
    }

    private companion object {
        const val MINUTE = 60_000L
        const val CHECK_LEAD = 3 * MINUTE
    }
}

/** Saves the reminders, because Android does not list alarms and drops them at a restart. Main thread only. */
object ReminderStore {

    private const val PREFS_NAME = "wienerlinien_reminders"
    private const val KEY_REMINDERS = "reminders"
    private val gson = Gson()

    fun all(context: Context): List<Reminder> = parse(prefs(context).getString(KEY_REMINDERS, null))

    fun upcoming(context: Context, now: Long = System.currentTimeMillis()): List<Reminder> =
        all(context).filter { it.departureMillis > now }.sortedBy { it.departureMillis }

    fun save(context: Context, reminder: Reminder) =
        write(context, all(context).filter { it.id != reminder.id } + reminder)

    fun remove(context: Context, id: Int) = write(context, all(context).filter { it.id != id })

    internal fun parse(json: String?): List<Reminder> = try {
        gson.fromJson<List<Reminder>>(json, object : TypeToken<List<Reminder>>() {}.type).orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    private fun write(context: Context, reminders: List<Reminder>) =
        prefs(context).edit().putString(KEY_REMINDERS, gson.toJson(reminders)).apply()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
