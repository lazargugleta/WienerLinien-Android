package com.wienerlinien.app.ui

import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wienerlinien.app.databinding.ActivityStopMapBinding
import com.wienerlinien.app.model.AppDatabase
import com.wienerlinien.app.model.DepartureItem
import com.wienerlinien.app.model.DepartureRepository
import com.wienerlinien.app.util.StopSearchUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private val repository by lazy { DepartureRepository(AppDatabase.getDatabase(this)) }
    private val overlay by lazy { StopMapOverlay(resources.displayMetrics.density, ::select) }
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
            overlays.add(this@StopMapActivity.overlay)
        }
        binding.close.setOnClickListener {
            departures?.cancel()
            overlay.selected = null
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
            overlay.stations = stations.values.toList()
            binding.map.invalidate()
            binding.hint.text = if (stations.isEmpty()) "No stops available" else "Tap a stop for next departures"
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
        outState.putString("station", overlay.selected?.name)
        outState.putString("line", filter)
        outState.putDouble("zoom", binding.map.zoomLevelDouble)
        outState.putDouble("lat", binding.map.mapCenter.latitude)
        outState.putDouble("lon", binding.map.mapCenter.longitude)
    }

    private fun select(station: Station, center: Boolean = true, restoredLine: String? = null) {
        departures?.cancel()
        overlay.selected = station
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
                val ids = station.platforms.map { it.rblNumber }
                while (true) {
                    val result = repository.fetchDepartures(ids)
                    latest = result
                    render(result)
                    delay(30_000)
                }
            }
        }
    }

    private fun render(result: Result<List<DepartureItem>>) {
        val items = nextDepartures(result.getOrNull().orEmpty(), System.currentTimeMillis())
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
        startActivity(Intent(this, AddStopActivity::class.java).putExtra(AddStopActivity.EXTRA_RBL, rbl))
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

internal fun nextDepartures(items: List<DepartureItem>, now: Long): List<DepartureItem> =
    items.mapNotNull { item ->
        // Room already adjusts minutes. The repository can also return an older in-memory
        // response on API errors, with the original countdown and live flag intact.
        val age = now - item.cachedAtMillis
        when {
            item.countdown < 0 -> null
            item.isCached && age >= 60_000 && item.countdown == 0 -> null
            item.isCached || age < 30_000 -> item
            else -> {
                val remaining = item.countdown - (age / 60_000).toInt()
                if (remaining < 0) null
                else item.copy(countdown = remaining, isCached = true, isRealtime = false)
            }
        }
    }
        .sortedBy { it.countdown }
        .distinctBy { it.lineName to it.towards }
