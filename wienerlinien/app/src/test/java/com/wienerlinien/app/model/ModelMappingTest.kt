package com.wienerlinien.app.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ModelMappingTest {

    @Test
    fun cachedDeparture_conversionTo_departureItem_preservesFields() {
        val cached = CachedDeparture(
            id = 1L,
            stopId = 101,
            rblNumber = 4116,
            lineName = "U1",
            lineType = "ptMetro",
            destination = "Leopoldau",
            countdown = 5,
            isRealtime = true,
            departureTimePlanned = "2026-10-14T10:00:00.000+0200",
            departureTimeReal = "2026-10-14T10:01:00.000+0200",
            cachedAtTimestamp = 1700000000000L
        )

        val item = cached.toDepartureItem(now = 1700000000000L)!!

        assertThat(item.lineName).isEqualTo("U1")
        assertThat(item.towards).isEqualTo("Leopoldau")
        assertThat(item.lineType).isEqualTo("ptMetro")
        assertThat(item.countdown).isEqualTo(5)
        assertThat(item.isRealtime).isFalse() // Cached data is never shown as live
        assertThat(item.rbl).isEqualTo(4116)
        assertThat(item.departureTimePlanned).isEqualTo("2026-10-14T10:00:00.000+0200")
        assertThat(item.departureTimeReal).isEqualTo("2026-10-14T10:01:00.000+0200")
        assertThat(item.isCached).isTrue()
        assertThat(item.cachedAtMillis).isEqualTo(1700000000000L)
    }

    @Test
    fun cachedDeparture_elapsedCountdownAdjustment_decrementsAccurately() {
        val baseTime = 1700000000000L
        val cached = CachedDeparture(
            rblNumber = 4200,
            lineName = "U2",
            destination = "Seestadt",
            countdown = 8,
            isRealtime = true,
            cachedAtTimestamp = baseTime
        )

        // 3 minutes elapsed
        val threeMinutesLater = baseTime + (3 * 60 * 1000L)
        val adjustedItem = cached.toDepartureItem(now = threeMinutesLater)!!

        assertThat(adjustedItem.countdown).isEqualTo(5) // 8 - 3 = 5
        assertThat(adjustedItem.isRealtime).isFalse()    // Cached data is marked scheduled/not live
        assertThat(adjustedItem.isCached).isTrue()
    }

    @Test
    fun cachedDeparture_departedTrip_isDropped() {
        val baseTime = 1700000000000L
        val cached = CachedDeparture(
            rblNumber = 4200,
            lineName = "U4",
            destination = "Hütteldorf",
            countdown = 4,
            isRealtime = true,
            cachedAtTimestamp = baseTime
        )

        val tenMinutesLater = baseTime + (10 * 60 * 1000L)
        assertThat(cached.toDepartureItem(now = tenMinutesLater)).isNull()
    }

    @Test
    fun savedStop_defaultValues_areValid() {
        val stop = SavedStop(
            rblNumber = 4100,
            stopName = "Schwedenplatz",
            lineName = null,
            lineType = null,
            direction = null,
            platformLines = null,
            customLabel = null
        )

        assertThat(stop.id).isEqualTo(0)
        assertThat(stop.maxDepartures).isEqualTo(3)
        assertThat(stop.sortOrder).isEqualTo(0)
        assertThat(stop.addedAt).isGreaterThan(0L)
    }
}
