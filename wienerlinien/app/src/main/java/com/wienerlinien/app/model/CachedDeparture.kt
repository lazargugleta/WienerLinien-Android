package com.wienerlinien.app.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity representing an offline cached transit departure.
 *
 * Correlates departure records with both the user's saved stop ([stopId])
 * and the physical platform RBL number ([rblNumber]).
 */
@Entity(
    tableName = "cached_departures",
    indices = [
        Index(value = ["stopId"], name = "index_cached_departures_stopId"),
        Index(value = ["rblNumber"], name = "index_cached_departures_rblNumber"),
        Index(value = ["cachedAtTimestamp"], name = "index_cached_departures_cachedAtTimestamp")
    ]
)
data class CachedDeparture(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val stopId: Int? = null,
    val rblNumber: Int,
    val lineName: String,
    val lineType: String? = null,
    val destination: String,
    val countdown: Int,
    val isRealtime: Boolean = false,
    val departureTimePlanned: String? = null,
    val departureTimeReal: String? = null,
    val cachedAtTimestamp: Long = System.currentTimeMillis()
)

/**
 * Converts a cached departure to a [DepartureItem], less the minutes since it was cached.
 * Returns null when the vehicle has already left.
 */
fun CachedDeparture.toDepartureItem(now: Long): DepartureItem? {
    val elapsedMinutes = maxOf(0, ((now - cachedAtTimestamp) / 60_000L).toInt())
    val remaining = countdown - elapsedMinutes
    if (remaining < 0) return null

    return DepartureItem(
        lineName = lineName,
        towards = destination,
        lineType = lineType,
        countdown = remaining,
        isRealtime = false, // Cached data is never live
        rbl = rblNumber,
        departureTimePlanned = departureTimePlanned,
        departureTimeReal = departureTimeReal,
        isCached = true,
        cachedAtMillis = cachedAtTimestamp
    )
}
