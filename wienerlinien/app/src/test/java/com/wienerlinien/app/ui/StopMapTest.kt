package com.wienerlinien.app.ui

import com.google.common.truth.Truth.assertThat
import com.wienerlinien.app.model.DepartureItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test

class StopMapTest {
    private val bus = DepartureItem("4A", "Karlsplatz", countdown = 3, rbl = 1490)

    @Test fun earliestPerDirectionAcrossPlatforms() {
        val opposite = bus.copy(towards = "Wittelsbachstraße", countdown = 0, rbl = 1502)
        val tram = bus.copy(lineName = "1", countdown = 1)
        val items = listOf(bus.copy(countdown = 10), bus, tram, opposite)
        assertThat(nextDepartures(items)).containsExactly(opposite, tram, bus).inOrder()
    }

    @Test fun onlyRecentLocationFixesCanSetTheInitialCenter() {
        val now = 100_000_000_000L
        assertThat(isRecentFix(now, now)).isTrue()
        assertThat(isRecentFix(now, now - 60_000_000_000L)).isTrue()
        assertThat(isRecentFix(now, now - 60_000_000_001L)).isFalse()
        assertThat(isRecentFix(now, now + 1)).isFalse()
    }

    @Test fun smallMovementsDoNotSwitchBetweenAdjacentStops() {
        assertThat(keepFocus(24f * 24, 20f * 20, 1f)).isTrue()
        assertThat(keepFocus(25f * 25, 20f * 20, 1f)).isFalse()
        assertThat(keepFocus(48f * 48, 40f * 40, 2f)).isTrue()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun continuingToPanDefersTheRequestUntilTheMapSettles() = runTest {
        var lastMovement = currentTime
        launch {
            repeat(5) {
                delay(90)
                lastMovement = currentTime
            }
        }
        awaitMapRest { currentTime - lastMovement }
        assertThat(currentTime).isEqualTo(570L)
    }
}
