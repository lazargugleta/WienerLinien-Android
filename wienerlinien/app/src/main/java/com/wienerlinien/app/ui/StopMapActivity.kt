package com.wienerlinien.app.ui

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wienerlinien.app.R
import com.wienerlinien.app.databinding.ActivityStopMapBinding
import com.wienerlinien.app.databinding.MapPreviewTripBinding
import com.wienerlinien.app.departureRepository
import com.wienerlinien.app.model.DepartureItem
import com.wienerlinien.app.util.StopSearchUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import java.io.File

class StopMapActivity : AppCompatActivity() {
    private lateinit var binding: ActivityStopMapBinding
    private val repository get() = departureRepository
    private val stopOverlay: StopMapOverlay by lazy { StopMapOverlay(resources.displayMetrics.density, ::select, ::positionPreview) }
    private var anchorX = 0
    private var anchorY = 0
    private var lastMotion = 0L
    private var departures: Job? = null
    private var filter: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().apply {
            userAgentValue = packageName
            osmdroidBasePath = File(cacheDir, "map")
            osmdroidTileCache = File(osmdroidBasePath, "tiles")
        }
        binding = ActivityStopMapBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.map.apply {
            setTileSource(object : OnlineTileSourceBase("ViennaGrey", 10, 19, 256, ".png",
                arrayOf("https://mapsneu.wien.gv.at/basemap/bmapgrau/normal/google3857/")) {
                override fun getTileURLString(index: Long) = baseUrl +
                    "${MapTileIndex.getZoom(index)}/${MapTileIndex.getY(index)}/${MapTileIndex.getX(index)}.png"
            })
            setTilesScaledToDpi(true)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            setScrollableAreaLimitDouble(BoundingBox(48.34, 16.65, 47.96, 15.85))
            controller.setZoom(savedInstanceState?.getDouble("zoom") ?: 15.0)
            controller.setCenter(GeoPoint(savedInstanceState?.getDouble("lat") ?: 48.205,
                savedInstanceState?.getDouble("lon") ?: 16.37))
            overlays.add(stopOverlay)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                stopOverlay.hovered.collectLatest { station ->
                    if (station == null) return@collectLatest
                    // Wait for the marker to expand and the map to settle, even on a slow drag.
                    delay(160)
                    awaitMapRest { SystemClock.uptimeMillis() - lastMotion }
                    preview(station)
                }
            }
        }
        binding.close.setOnClickListener {
            departures?.cancel()
            stopOverlay.selected = null
            binding.overview.isVisible = false
            binding.hint.isVisible = true
            binding.map.invalidate()
        }
        lifecycleScope.launch {
            val stations = withContext(Dispatchers.Default) {
                StopSearchUtil.allStops().filter {
                    it.latitude in 47.96..48.34 && it.longitude in 15.85..16.65
                }.groupBy { it.stopName }.mapValues { Station(it.value) }
            }
            stopOverlay.stations = stations.values.toList()
            binding.map.invalidate()
            binding.hint.text = if (stations.isEmpty()) "No stops available" else getString(R.string.map_hint)
            binding.search.setAdapter(ArrayAdapter(this@StopMapActivity,
                android.R.layout.simple_dropdown_item_1line, stations.keys.toList()))
            binding.search.setOnItemClickListener { parent, _, position, _ ->
                val name = parent.getItemAtPosition(position) as String
                binding.search.setText("", false)
                binding.search.clearFocus()
                WindowInsetsControllerCompat(window, binding.root).hide(WindowInsetsCompat.Type.ime())
                stations[name]?.let(::select)
            }
            stations[savedInstanceState?.getString("station")]?.let {
                select(it, center = false, restoredLine = savedInstanceState?.getString("line"))
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("station", stopOverlay.selected?.name)
        outState.putString("line", filter)
        outState.putDouble("zoom", binding.map.zoomLevelDouble)
        outState.putDouble("lat", binding.map.mapCenter.latitude)
        outState.putDouble("lon", binding.map.mapCenter.longitude)
    }

    private fun select(station: Station, center: Boolean = true, restoredLine: String? = null) {
        departures?.cancel()
        stopOverlay.selected = station
        binding.hint.isVisible = false
        binding.overview.isVisible = true
        binding.overview.scrollTo(0, 0)
        binding.stopName.text = station.name
        binding.status.text = "Loading departures…"
        binding.rows.removeAllViews()
        binding.map.invalidate()
        if (center) binding.map.controller.animateTo(station.center, maxOf(15.0, binding.map.zoomLevelDouble), 280L)
        filter = restoredLine?.takeIf { it in station.lines }
        var latest: Result<List<DepartureItem>>? = null
        binding.lines.setOnCheckedStateChangeListener(null)
        binding.lines.removeAllViews()
        binding.lineScroll.scrollTo(0, 0)
        binding.lineScroll.isVisible = station.lines.size > 1
        for (line in listOf("All") + station.lines) {
            binding.lines.addView(Chip(this).apply {
                text = line
                isCheckable = true
                isChecked = line == (filter ?: "All")
            })
        }
        binding.lines.setOnCheckedStateChangeListener { group, ids ->
            val selected = ids.firstOrNull() ?: return@setOnCheckedStateChangeListener
            filter = group.findViewById<Chip>(selected).text.toString().takeUnless { it == "All" }
            latest?.let { render(it) }
        }
        binding.add.setOnClickListener {
            val line = filter
            val platforms = station.platforms.filter { line == null || line in it.lines.split(", ") }
            if (platforms.size == 1) add(platforms.first().rblNumber)
            else {
                val items = latest?.getOrNull().orEmpty()
                val choices = platforms.map { stop ->
                    val destination = items.firstOrNull {
                        it.rbl == stop.rblNumber && (line == null || it.lineName == line)
                    }?.towards.orEmpty()
                    val label = "${stop.lines} · Steig ${stop.platform ?: "?"} · RBL ${stop.rblNumber}"
                    if (destination.isBlank()) label else "$label\n→ $destination"
                }
                MaterialAlertDialogBuilder(this)
                    .setTitle(station.name)
                    .setItems(choices.toTypedArray()) { _, i -> add(platforms[i].rblNumber) }
                    .show()
            }
        }
        departures = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                watchDepartures(station) { result ->
                    latest = result
                    render(result)
                }
            }
        }
    }

    private suspend fun watchDepartures(station: Station, render: (Result<List<DepartureItem>>) -> Unit) {
        val ids = station.platforms.map { it.rblNumber }
        while (true) {
            render(repository.fetchDepartures(ids))
            delay(30_000)
        }
    }

    private suspend fun preview(station: Station) = coroutineScope {
        val loading = launch {
            delay(200)
            showPreview(station, null)
        }
        try {
            watchDepartures(station) { result ->
                loading.cancel()
                showPreview(station, result)
            }
        } finally {
            binding.peek.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f)
                .setDuration(100).withEndAction { binding.peek.visibility = View.INVISIBLE }
        }
    }

    private fun positionPreview(x: Int, y: Int): Unit = with(binding.peek) {
        if (x != anchorX || y != anchorY) lastMotion = SystemClock.uptimeMillis()
        anchorX = x
        anchorY = y
        // Leave the outgoing card at its old stop while it fades out.
        if (tag !== stopOverlay.hovered.value) return@with
        val margin = 8f * resources.displayMetrics.density
        val gap = 3.5f * margin
        translationX = (x - width / 2f).coerceIn(margin, maxOf(margin, binding.map.width - width - margin))
        val above = y - gap - height
        val top = if (above >= margin) above else y + gap
        translationY = top.coerceIn(margin, maxOf(margin, binding.map.height - height - margin))
        pivotX = (x - translationX).coerceIn(0f, width.toFloat())
        pivotY = if (above >= margin) height.toFloat() else 0f
    }

    private fun showPreview(station: Station, result: Result<List<DepartureItem>>?) = with(binding) {
        if (stopOverlay.hovered.value !== station || stopOverlay.selected != null) return@with
        val items = result?.getOrNull().orEmpty()
        peek.tag = station
        peekName.text = station.name
        val status = when {
            result == null -> R.string.preview_loading
            result.isFailure -> R.string.map_preview_unavailable
            items.isEmpty() -> R.string.map_preview_empty
            items.any { it.isCached } -> R.string.preview_cached
            else -> null
        }
        peekStatus.isVisible = status != null
        if (status != null) peekStatus.setText(status)
        firstTrip.bindTrip(items.getOrNull(0))
        secondTrip.bindTrip(items.getOrNull(1))
        peek.doOnPreDraw {
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                stopOverlay.hovered.value !== station || stopOverlay.selected != null) return@doOnPreDraw
            positionPreview(anchorX, anchorY)
            if (!peek.isVisible || peek.alpha < 1f) {
                peek.animate().cancel()
                if (!peek.isVisible) peek.alpha = 0f
                peek.scaleX = 0.9f + 0.1f * peek.alpha
                peek.scaleY = peek.scaleX
                peek.isVisible = true
                peek.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(170)
            }
        }
    }

    private fun MapPreviewTripBinding.bindTrip(item: DepartureItem?) {
        root.isVisible = item != null
        if (item == null) return
        line.text = item.lineName
        line.background.mutate().setTint(VehicleBadgeHelper.getLineColor(item.lineName, item.lineType))
        destination.text = item.towards
        time.text = CountdownFormatter.formatCountdown(item.countdown)
    }

    private fun render(result: Result<List<DepartureItem>>) {
        val items = nextDepartures(result.getOrNull().orEmpty())
            .filter { filter == null || it.lineName == filter }
        binding.status.text = when {
            result.isFailure -> "Departures unavailable · Retrying in 30 s"
            items.isEmpty() -> "No upcoming departures"
            items.any { it.isCached } -> "Next departures · Cached"
            else -> "Next departures"
        }
        binding.rows.removeAllViews()
        for (item in items) {
            binding.rows.addView(DepartureRowView(this@StopMapActivity).apply {
                minimumHeight = (52 * resources.displayMetrics.density).toInt()
                bind(item)
            })
        }
    }

    private fun add(rbl: Int) {
        startActivity(Intent(this, AddStopActivity::class.java)
            .putExtra(AddStopActivity.EXTRA_RBL, rbl)
            .putExtra(AddStopActivity.EXTRA_LINE, filter))
    }

    override fun onResume() {
        super.onResume()
        binding.map.onResume()
    }

    override fun onPause() {
        binding.map.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        binding.map.onDetach()
        super.onDestroy()
    }
}

internal suspend fun awaitMapRest(stillForMillis: () -> Long) {
    while (true) {
        val remaining = 120L - stillForMillis()
        if (remaining <= 0) return
        delay(remaining)
    }
}

internal fun nextDepartures(items: List<DepartureItem>): List<DepartureItem> =
    items.sortedBy { it.countdown }.distinctBy { it.lineName to it.towards }
