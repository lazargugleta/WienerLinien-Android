package com.wienerlinien.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import com.wienerlinien.app.departureRepository
import com.wienerlinien.app.model.*
import com.wienerlinien.app.util.StopSearchUtil
import com.wienerlinien.app.widget.DepartureWidgetProvider
import kotlinx.coroutines.*

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = application.departureRepository

    val savedStops: LiveData<List<SavedStop>> = repository.savedStops.asLiveData()

    private val _departures = MutableLiveData<Map<Int, List<DepartureItem>>>()
    val departures: LiveData<Map<Int, List<DepartureItem>>> = _departures

    private val _isLoading = MutableLiveData(false)
    val isLoading: LiveData<Boolean> = _isLoading

    private val _error = MutableLiveData<String?>()
    val error: LiveData<String?> = _error

    private val _lastUpdated = MutableLiveData<Long>(0)
    val lastUpdated: LiveData<Long> = _lastUpdated

    enum class FilterMode { ALL, HOME, WORK, NEARBY }

    private val _currentFilter = MutableLiveData(FilterMode.ALL)
    val currentFilter: LiveData<FilterMode> = _currentFilter

    private val _disruptions = MutableLiveData<List<TrafficInfoItem>>(emptyList())
    val disruptions: LiveData<List<TrafficInfoItem>> = _disruptions

    private val _nearbyStops = MutableLiveData<List<StopSearchUtil.NearbyStop>>(emptyList())
    val nearbyStops: LiveData<List<StopSearchUtil.NearbyStop>> = _nearbyStops

    fun setFilterMode(mode: FilterMode) {
        _currentFilter.value = mode
    }

    fun loadDisruptions() {
        viewModelScope.launch {
            val result = repository.fetchDisruptions()
            result.onSuccess { items ->
                _disruptions.value = items
            }
        }
    }

    fun updateStopCommute(stopId: Int, isHome: Boolean, isWork: Boolean) {
        viewModelScope.launch {
            repository.updateStopCommute(stopId, isHome, isWork)
            broadcastWidgetUpdate()
        }
    }

    fun toggleHomeStop(stop: SavedStop) {
        viewModelScope.launch {
            repository.toggleHomeStop(stop.id)
            broadcastWidgetUpdate()
        }
    }

    fun toggleWorkStop(stop: SavedStop) {
        viewModelScope.launch {
            repository.toggleWorkStop(stop.id)
            broadcastWidgetUpdate()
        }
    }

    fun searchNearbyStops(lat: Double, lon: Double) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                // Keep displayed nearby list aligned with fetched RBLs so no card stays blank
                val nearby = StopSearchUtil.findNearbyStops(lat, lon, limit = 10)
                _nearbyStops.value = nearby
                fetchDepartures()
            } finally {
                _isLoading.value = false
            }
        }
    }

    // 30-second auto-refresh (Wiener Linien fair-use minimum = 15s)
    private val REFRESH_INTERVAL_MS = 30_000L
    private var refreshJob: Job? = null

    fun startAutoRefresh() {
        stopAutoRefresh()
        refreshJob = viewModelScope.launch {
            while (isActive) {
                fetchDepartures()
                loadDisruptions()
                // Broadcast to home screen widgets while app is in foreground
                broadcastWidgetUpdate()
                delay(REFRESH_INTERVAL_MS)
            }
        }
    }

    fun stopAutoRefresh() {
        refreshJob?.cancel()
        refreshJob = null
    }

    fun manualRefresh() {
        viewModelScope.launch {
            fetchDepartures(forceRefresh = true)
            loadDisruptions()
            broadcastWidgetUpdate()
        }
    }

    private suspend fun fetchDepartures(forceRefresh: Boolean = false) {
        val stops = repository.getAllStopsOnce()
        val nearbyRbls = if (_currentFilter.value == FilterMode.NEARBY) {
            _nearbyStops.value?.map { it.stop.rblNumber } ?: emptyList()
        } else {
            emptyList()
        }
        val rblNumbers = (stops.map { it.rblNumber } + nearbyRbls).distinct()

        if (rblNumbers.isEmpty()) {
            _departures.value = emptyMap()
            _isLoading.value = false
            _error.value = null
            _lastUpdated.value = 0
            return
        }

        _isLoading.value = true
        _error.value = null

        try {
            val result = repository.fetchDepartures(rblNumbers, forceRefresh = forceRefresh)
            result.onSuccess { allItems ->
                _departures.value = allItems.groupBy { it.rbl }
                val isOffline = allItems.any { it.isCached }
                if (isOffline) {
                    _error.value = "Offline. Showing cached departures."
                    val lastUpdatedMillis = allItems.maxOfOrNull { it.cachedAtMillis } ?: System.currentTimeMillis()
                    _lastUpdated.value = lastUpdatedMillis
                } else {
                    _error.value = null
                    _lastUpdated.value = System.currentTimeMillis()
                }
            }
            result.onFailure {
                _departures.value = emptyMap()
                _lastUpdated.value = 0
                _error.value = "Departures unavailable. Check your connection and retry."
            }
        } finally {
            _isLoading.value = false
        }
    }

    private fun broadcastWidgetUpdate() {
        DepartureWidgetProvider.updateAllWidgets(getApplication(), forceRefresh = false)
    }

    fun deleteStop(stop: SavedStop) {
        viewModelScope.launch {
            repository.deleteStop(stop)
            broadcastWidgetUpdate()
        }
    }

    fun saveStop(stop: SavedStop) {
        viewModelScope.launch {
            val stopToSave = if (stop.id == 0 && stop.sortOrder == 0) {
                val existing = repository.getAllStopsOnce()
                val nextOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
                stop.copy(sortOrder = nextOrder)
            } else {
                stop
            }
            repository.saveStop(stopToSave)
            fetchDepartures(forceRefresh = true)
            broadcastWidgetUpdate()
        }
    }

    fun reorderStops(stops: List<SavedStop>) {
        viewModelScope.launch {
            repository.updateStopsOrder(stops)
            broadcastWidgetUpdate()
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopAutoRefresh()
    }
}
