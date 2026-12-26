package com.wienerlinien.app.alarm

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.wienerlinien.app.model.DepartureItem
import org.junit.Test

class ReminderTest {

    private val minute = 60_000L
    private val reminder = Reminder(
        id = 1, line = "U1", destination = "Oberlaa", stop = "Stephansplatz", rbl = 4111,
        plannedTime = "10:20", departureMillis = 20 * minute, minutesBefore = 5
    )

    private fun departure(
        countdown: Int, planned: String? = "10:20", line: String = "U1", cached: Boolean = false, rbl: Int = 4111
    ) = DepartureItem(
        lineName = line, towards = "Oberlaa", countdown = countdown, rbl = rbl,
        departureTimePlanned = planned, isCached = cached
    )

    @Test
    fun belongsToItsOwnRideOnly() {
        assertThat(reminder.isFor(departure(countdown = 20))).isTrue()
        // A delay or saved data does not change the ride
        assertThat(reminder.isFor(departure(countdown = 26, cached = true))).isTrue()
        assertThat(reminder.isFor(departure(countdown = 20, planned = "10:25"))).isFalse()
        assertThat(reminder.isFor(departure(countdown = 20, line = "U3"))).isFalse()
        assertThat(reminder.isFor(departure(countdown = 20, rbl = 4112))).isFalse()
        assertThat(reminder.copy(plannedTime = null).isFor(departure(countdown = 20, planned = null))).isFalse()
    }

    @Test
    fun wakesUpThreeMinutesEarlyToReadTheLiveTime() {
        assertThat(reminder.nextWakeMillis(now = 0, checkEarly = true)).isEqualTo(12 * minute)
        assertThat(reminder.nextWakeMillis(now = 12 * minute, checkEarly = true)).isEqualTo(15 * minute)
        assertThat(reminder.nextWakeMillis(now = 0, checkEarly = false)).isEqualTo(15 * minute)
        assertThat(reminder.nextWakeMillis(now = 16 * minute, checkEarly = true)).isEqualTo(16 * minute)
    }

    @Test
    fun aDelayMovesTheAlert() {
        val now = 15 * minute
        assertThat(reminder.isDue(now)).isTrue()
        val late = reminder.withLiveTime(listOf(departure(countdown = 9)), now)
        assertThat(late.isDue(now)).isFalse()
        assertThat(late.alertMillis).isEqualTo(19 * minute)
        assertThat(late.id).isEqualTo(reminder.id)
    }

    @Test
    fun anEarlyTripIsDueAtOnceWithItsRealMinutes() {
        val now = 12 * minute
        val early = reminder.withLiveTime(listOf(departure(countdown = 4)), now)
        assertThat(early.isDue(now)).isTrue()
        assertThat(early.minutesLeft(now)).isEqualTo(4)
    }

    @Test
    fun otherTripsAndCachedDataDoNotMoveTheAlert() {
        val others = listOf(
            departure(countdown = 1, planned = "10:15"),
            departure(countdown = 1, line = "U3"),
            departure(countdown = 1, cached = true)
        )
        assertThat(reminder.withLiveTime(others, now = 0)).isEqualTo(reminder)
        val withoutPlan = reminder.copy(plannedTime = null)
        assertThat(withoutPlan.withLiveTime(listOf(departure(1)), now = 0)).isEqualTo(withoutPlan)
    }

    @Test
    fun aLateAlertNeverShowsNegativeMinutes() {
        assertThat(reminder.minutesLeft(now = 25 * minute)).isEqualTo(0)
    }

    @Test
    fun savedRemindersSurviveARestartAndBadDataIsIgnored() {
        assertThat(ReminderStore.parse(Gson().toJson(listOf(reminder)))).containsExactly(reminder)
        assertThat(ReminderStore.parse(null)).isEmpty()
        assertThat(ReminderStore.parse("{broken")).isEmpty()
    }
}
