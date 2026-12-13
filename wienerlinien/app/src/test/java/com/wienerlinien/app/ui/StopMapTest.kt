package com.wienerlinien.app.ui

import com.google.common.truth.Truth.assertThat
import com.wienerlinien.app.model.DepartureItem
import org.junit.Test

class StopMapTest {
    private val bus = DepartureItem("4A", "Karlsplatz", countdown = 3, rbl = 1490)

    @Test fun earliestPerDirectionAcrossPlatforms() {
        val opposite = bus.copy(towards = "Wittelsbachstraße", countdown = 0, rbl = 1502)
        val tram = bus.copy(lineName = "1", countdown = 1)
        val items = listOf(bus.copy(countdown = 10), bus, tram, opposite)
        assertThat(nextDepartures(items)).containsExactly(opposite, tram, bus).inOrder()
    }
}
