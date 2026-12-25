package com.wienerlinien.app.model

import androidx.room.*

@Dao
interface CachedDepartureDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDepartures(departures: List<CachedDeparture>): List<Long>

    @Query("SELECT * FROM cached_departures WHERE rblNumber IN (:rblNumbers) ORDER BY countdown ASC")
    suspend fun getDeparturesForRbls(rblNumbers: List<Int>): List<CachedDeparture>

    @Query("DELETE FROM cached_departures WHERE stopId = :stopId")
    suspend fun deleteForStop(stopId: Int): Int

    @Query("DELETE FROM cached_departures WHERE rblNumber = :rblNumber")
    suspend fun deleteForRbl(rblNumber: Int): Int

    @Query("DELETE FROM cached_departures WHERE rblNumber IN (:rblNumbers)")
    suspend fun deleteForRbls(rblNumbers: List<Int>): Int

    @Query("DELETE FROM cached_departures WHERE cachedAtTimestamp < :cutoffTimestamp")
    suspend fun deleteOldDepartures(cutoffTimestamp: Long): Int

    @Transaction
    suspend fun replaceDeparturesForRbls(rblNumbers: List<Int>, departures: List<CachedDeparture>) {
        deleteForRbls(rblNumbers)
        insertDepartures(departures)
    }
}
