package com.wienerlinien.app.alarm

import android.os.Build
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DepartureAlarmManagerTest {

    @Test
    fun onlyOffersRemindersThatAreStillInTheFuture() {
        assertThat(DepartureAlarmManager.reminderOptions(1)).isEmpty()
        assertThat(DepartureAlarmManager.reminderOptions(2)).containsExactly(1)
        assertThat(DepartureAlarmManager.reminderOptions(5)).containsExactly(1, 3).inOrder()
        assertThat(DepartureAlarmManager.reminderOptions(11)).containsExactly(1, 3, 5, 10).inOrder()
    }

    @Test
    fun computeLeadAndDelayMinutes_normalCase_subtractsLeadTime() {
        val (lead, delay) = DepartureAlarmManager.computeLeadAndDelayMinutes(countdownMinutes = 10, minutesBefore = 3)
        assertThat(lead).isEqualTo(3)
        assertThat(delay).isEqualTo(7)
    }

    @Test
    fun computeLeadAndDelayMinutes_leadLargerThanCountdown_clampsToCountdownMinusOne() {
        val (lead, delay) = DepartureAlarmManager.computeLeadAndDelayMinutes(countdownMinutes = 3, minutesBefore = 5)
        assertThat(lead).isEqualTo(2)
        assertThat(delay).isEqualTo(1)
    }

    @Test
    fun computeLeadAndDelayMinutes_countdownOneOrZero_clampsSafelyWithoutNegativeDelay() {
        val (lead1, delay1) = DepartureAlarmManager.computeLeadAndDelayMinutes(countdownMinutes = 1, minutesBefore = 3)
        assertThat(lead1).isEqualTo(1)
        assertThat(delay1).isEqualTo(0)

        val (lead0, delay0) = DepartureAlarmManager.computeLeadAndDelayMinutes(countdownMinutes = 0, minutesBefore = 3)
        assertThat(lead0).isEqualTo(1)
        assertThat(delay0).isEqualTo(0)
    }

    @Test
    fun computeLeadAndDelayMinutes_zeroOrNegativeMinutesBefore_clampsLeadToOne() {
        val (lead, delay) = DepartureAlarmManager.computeLeadAndDelayMinutes(countdownMinutes = 5, minutesBefore = 0)
        assertThat(lead).isEqualTo(1)
        assertThat(delay).isEqualTo(4)
    }

    @Test
    fun exactAlarmsAllowed_beforeAndroid12_permissionIsNotNeeded() {
        assertThat(
            DepartureAlarmManager.exactAlarmsAllowed(Build.VERSION_CODES.R, permissionGranted = false)
        ).isTrue()
    }

    @Test
    fun exactAlarmsAllowed_android12AndNewer_requiresThePermission() {
        assertThat(
            DepartureAlarmManager.exactAlarmsAllowed(Build.VERSION_CODES.S, permissionGranted = true)
        ).isTrue()
        assertThat(
            DepartureAlarmManager.exactAlarmsAllowed(Build.VERSION_CODES.S, permissionGranted = false)
        ).isFalse()
        assertThat(
            DepartureAlarmManager.exactAlarmsAllowed(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, permissionGranted = false)
        ).isFalse()
    }

    @Test
    fun reminderSnackbarText_warnsAboutLatenessOnlyWhenExactAlarmsAreBlocked() {
        val exactText = DepartureAlarmManager.reminderSnackbarText(minutesBefore = 5, exact = true)
        val inexactText = DepartureAlarmManager.reminderSnackbarText(minutesBefore = 5, exact = false)

        assertThat(exactText).contains("5 min")
        assertThat(exactText).doesNotContain("may be late")
        assertThat(inexactText).startsWith(exactText)
        assertThat(inexactText).contains("but it may be late. Allow exact alarms for on-time reminders.")
    }

    @Test
    fun reminderKey_identifiesTheTripByItsPlannedTime() {
        fun key(planned: String?, trigger: Long) =
            DepartureAlarmManager.reminderKey("U1", "Oberlaa", "Stephansplatz", planned, trigger)

        // A second reminder for the same trip replaces the first
        assertThat(key("10:00", trigger = 1L)).isEqualTo(key("10:00", trigger = 2L))
        // The next trip keeps its own reminder
        assertThat(key("10:00", trigger = 1L)).isNotEqualTo(key("10:05", trigger = 1L))
        // Without a planned time, the trigger time separates reminders
        assertThat(key(null, trigger = 1L)).isNotEqualTo(key(null, trigger = 2L))
    }
}
