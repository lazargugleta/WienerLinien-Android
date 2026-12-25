package com.wienerlinien.app.model

import com.wienerlinien.app.api.ApiClient
import com.wienerlinien.app.api.WienerLinienApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

class DepartureRepository(
    private val db: AppDatabase,
    private val api: WienerLinienApiService = ApiClient.apiService
) {

    private val savedStopDao = db.savedStopDao()
    private val cachedDepartureDao = db.cachedDepartureDao()

    val savedStops: Flow<List<SavedStop>> = savedStopDao.getAllStops()

    private data class Snapshot(val timestamp: Long, val items: List<DepartureItem>)
    private val recent = ConcurrentHashMap<Int, Snapshot>()

    /**
     * Fetch departures for one or more RBL numbers.
     * Guaranteed safe against empty lists (avoids API error 321).
     * Automatically caches fresh results and falls back to Room cache when offline.
     */
    suspend fun fetchDepartures(
        rblNumbers: List<Int>,
        forceRefresh: Boolean = false
    ): Result<List<DepartureItem>> = withContext(Dispatchers.IO) {
        val validRbls = rblNumbers.filter { it > 0 }.distinct()

        // Guard against empty query: prevent Retrofit query parameter omission -> avoids API error 321
        if (validRbls.isEmpty()) {
            return@withContext Result.success(emptyList())
        }

        val now = System.currentTimeMillis()

        // Reuse a complete, recent batch across screens and widgets, including empty platforms.
        recent.forEach { (id, snapshot) ->
            if (now - snapshot.timestamp !in 0L until 15_000L) recent.remove(id, snapshot)
        }
        if (!forceRefresh) {
            val snapshots = validRbls.mapNotNull { recent[it] }
            if (snapshots.size == validRbls.size) {
                return@withContext Result.success(snapshots.flatMap { it.items }.sortedBy { it.countdown })
            }
        }

        try {
            var response = api.getMonitor(stopId = validRbls)
            var body = response.body()

            // Handle rate limit (API 316): back off 1.2s and retry once
            if (response.isSuccessful && body?.message?.messageCode == 316) {
                android.util.Log.w("DepartureRepository", "Wiener Linien API rate limit 316 hit, waiting 1.2s before retry...")
                kotlinx.coroutines.delay(1200)
                response = api.getMonitor(stopId = validRbls)
                body = response.body()
            }

            if (!response.isSuccessful || body?.message?.value != "OK") {
                val code = body?.message?.messageCode
                val msg = when (code) {
                    311 -> "Database unavailable"
                    312 -> "Stop does not exist"
                    316 -> "Query limit reached"
                    320 -> "Invalid query parameter"
                    321 -> "Missing query parameter"
                    322 -> "No data available"
                    else -> "API error ${response.code()}"
                }
                android.util.Log.w("DepartureRepository", "API responded with non-OK status: code=$code, msg=$msg, httpCode=${response.code()}")

                val cached = loadCachedDepartures(validRbls)
                if (cached.isNotEmpty()) {
                    return@withContext Result.success(cached)
                }
                return@withContext Result.failure(Exception(msg))
            }

            val monitors = body.data?.monitors ?: emptyList()
            val items = mutableListOf<DepartureItem>()
            val cacheEntities = mutableListOf<CachedDeparture>()

            for (monitor in monitors) {
                val stopTitle = monitor.locationStop?.properties?.title ?: "Unknown Stop"
                val rbl = monitor.locationStop?.properties?.attributes?.rbl?.takeIf { it > 0 }
                    ?: if (validRbls.size == 1) validRbls[0] else 0

                for (line in monitor.lines ?: emptyList()) {
                    val lineName = line.name ?: "?"
                    val lineType = line.type ?: "ptBusCity"
                    val lineTowards = line.towards ?: ""
                    val lineRealtimeSupported = line.realtimeSupported ?: true
                    val departures = line.departures?.departure ?: emptyList()

                    for (dep in departures.take(5)) {
                        val countdown = dep.departureTime?.countdown?.takeIf { it >= 0 } ?: continue
                        val timePlanned = dep.departureTime.timePlanned
                        val timeReal = dep.departureTime.timeReal
                        val vehTowards = dep.vehicle?.towards
                        val vehRealtimeSupported = dep.vehicle?.realtimeSupported ?: true

                        // Live vs scheduled detection
                        val isRealtime = !timeReal.isNullOrBlank() && lineRealtimeSupported && vehRealtimeSupported

                        val towards = vehTowards?.takeIf { it.isNotBlank() }
                            ?: lineTowards.takeIf { it.isNotBlank() }
                            ?: ""

                        val item = DepartureItem(
                            lineName = lineName,
                            towards = towards,
                            lineType = lineType,
                            countdown = countdown,
                            isRealtime = isRealtime,
                            isBarrierFree = line.barrierFree == true || dep.vehicle?.barrierFree == true,
                            hasTrafficJam = line.trafficjam == true,
                            stopTitle = stopTitle,
                            rbl = rbl,
                            departureTimePlanned = timePlanned,
                            departureTimeReal = timeReal,
                            isCached = false,
                            cachedAtMillis = now
                        )
                        items.add(item)

                        cacheEntities.add(
                            CachedDeparture(
                                rblNumber = rbl,
                                lineName = lineName,
                                lineType = lineType,
                                destination = towards,
                                countdown = countdown,
                                isRealtime = isRealtime,
                                departureTimePlanned = timePlanned,
                                departureTimeReal = timeReal,
                                cachedAtTimestamp = now
                            )
                        )
                    }
                }
            }

            // An empty successful monitor also supersedes any previous departures.
            cachedDepartureDao.replaceDeparturesForRbls(validRbls, cacheEntities)
            items.sortBy { it.countdown }
            for (rbl in validRbls) {
                recent[rbl] = Snapshot(now, items.filter { it.rbl == rbl })
            }
            Result.success(items)

        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("DepartureRepository", "Network fetch failed for RBLs $validRbls, falling back to cache: ${e.message}")
            // Network failure: fallback to Room cache
            val cached = loadCachedDepartures(validRbls)
            if (cached.isNotEmpty()) {
                Result.success(cached)
            } else {
                Result.failure(e)
            }
        }
    }

    /**
     * Load cached departures and adjust countdown times according to elapsed minutes.
     * Null-safe against unit test mocks.
     */
    private suspend fun loadCachedDepartures(rblNumbers: List<Int>): List<DepartureItem> {
        rblNumbers.forEach { recent.remove(it) }
        val cachedList = (cachedDepartureDao.getDeparturesForRbls(rblNumbers) as List<CachedDeparture>?) ?: emptyList()
        val now = System.currentTimeMillis()

        return cachedList.mapNotNull { it.toDepartureItem(now) }.sortedBy { it.countdown }
    }

    suspend fun pruneStaleCache(maxAgeMillis: Long = 24 * 3600 * 1000L) {
        withContext(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - maxAgeMillis
            cachedDepartureDao.deleteOldDepartures(cutoff)
        }
    }

    // ── DB operations ──────────────────────────────────────────────────────

    suspend fun saveStop(stop: SavedStop): Long = savedStopDao.insert(stop)

    suspend fun deleteStop(stop: SavedStop) {
        savedStopDao.delete(stop)
        cachedDepartureDao.deleteForStop(stop.id)
        val remaining = (savedStopDao.getAllStopsOnce() as List<SavedStop>?) ?: emptyList()
        if (remaining.none { it.id != stop.id && it.rblNumber == stop.rblNumber }) {
            cachedDepartureDao.deleteForRbl(stop.rblNumber)
            recent.remove(stop.rblNumber)
        }
    }

    suspend fun updateStop(stop: SavedStop) = savedStopDao.update(stop)

    suspend fun updateStopsOrder(stops: List<SavedStop>) = withContext(Dispatchers.IO) {
        val updated = stops.mapIndexed { index, stop ->
            stop.copy(sortOrder = index)
        }
        savedStopDao.updateAll(updated)
    }

    suspend fun fetchDisruptions(): Result<List<TrafficInfoItem>> = withContext(Dispatchers.IO) {
        try {
            val response = api.getTrafficInfoList()
            if (response.isSuccessful) {
                val items = response.body()?.data?.trafficInfos ?: emptyList()
                Result.success(items)
            } else {
                Result.failure(Exception("HTTP ${response.code()}"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateStopCommute(stopId: Int, isHome: Boolean, isWork: Boolean) = withContext(Dispatchers.IO) {
        val stop = savedStopDao.getById(stopId) ?: return@withContext
        savedStopDao.update(stop.copy(isHome = isHome, isWork = isWork))
    }

    suspend fun getAllStopsOnce(): List<SavedStop> = savedStopDao.getAllStopsOnce()
}

/** Applies the line and direction filters of a saved stop. */
fun filterDeparturesForStop(items: List<DepartureItem>, stop: SavedStop): List<DepartureItem> =
    items.filter { item ->
        (stop.lineName.isNullOrBlank() || item.lineName.equals(stop.lineName, ignoreCase = true)) &&
            matchesDirectionFilter(item, stop.direction.orEmpty().trim())
    }

private fun matchesDirectionFilter(item: DepartureItem, direction: String): Boolean {
    // AddStopActivity stores a platform ID such as "1", "12" or "A" here, which is not a destination.
    val isPlatformId = direction.length <= 1 || (direction.length == 2 && direction.all { it.isDigit() })
    return isPlatformId || item.towards.contains(direction, ignoreCase = true)
}
