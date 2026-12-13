package com.wienerlinien.app.ui

import com.google.common.truth.Truth.assertThat
import com.wienerlinien.app.model.DepartureItem
import org.junit.Test

class StopMapTest {
    private val bus = DepartureItem("4A", "Karlsplatz", countdown = 3, rbl = 1490)

    @Test fun earliestPerDirectionAcrossPlatforms() {
        val opposite = bus.copy(towards = "Wittelsbachstraße", countdown = 0, rbl = 1502)
        val tram = bus.copy(lineName = "1", countdown = 1)
        val items = listOf(bus.copy(countdown = 10), bus, tram, opposite, bus.copy(countdown = -1))
        assertThat(nextDepartures(items, 0)).containsExactly(opposite, tram, bus).inOrder()
    }

    @Test fun olderNetworkFallbackIsAdjustedAndNeverMarkedLive() {
        val fallback = nextDepartures(listOf(bus), 120_000).single()
        assertThat(fallback.countdown).isEqualTo(1)
        assertThat(fallback.isCached).isTrue()
        assertThat(fallback.isRealtime).isFalse()
        assertThat(nextDepartures(listOf(bus), 240_000)).isEmpty()
    }

    @Test fun expiredCacheDoesNotShowDepartedBusesAsDueNow() {
        val cached = bus.copy(isCached = true, isRealtime = false)
        val due = cached.copy(countdown = 0)
        assertThat(nextDepartures(listOf(due), 59_999)).containsExactly(due)
        assertThat(nextDepartures(listOf(due, cached), 60_000)).containsExactly(cached)
        assertThat(nextDepartures(emptyList(), 0)).isEmpty()
    }
}
