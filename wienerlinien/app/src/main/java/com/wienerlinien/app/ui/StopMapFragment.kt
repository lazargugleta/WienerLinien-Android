package com.wienerlinien.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.wienerlinien.app.R
import com.wienerlinien.app.databinding.FragmentStopMapBinding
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

/** The map tab. While another tab is open it is paused, so it loads no departures. */
class StopMapFragment : Fragment() {
    private lateinit var binding: FragmentStopMapBinding
    private val repository get() = requireContext().departureRepository
    private val stopOverlay: StopMapOverlay by lazy { StopMapOverlay(resources.displayMetrics.density, ::select, ::positionPreview) }
    private var anchorX = 0
    private var anchorY = 0
    private var lastMotion = 0L
    private var departures: Job? = null
    private var filter: String? = null
    private val mapBounds = BoundingBox(48.34, 16.65, 47.96, 15.85)
    private val locator = StopLocator(this, ::requireContext, { location ->
        val point = GeoPoint(location)
        if (mapBounds.contains(point)) {
            if (stopOverlay.selected != null) binding.close.performClick()
            stopOverlay.location = point
            binding.map.controller.stopAnimation(false)
            binding.map.controller.setCenter(point)
            binding.map.invalidate()
        } else {
            locationError(R.string.location_outside)
        }
    }, ::locationError)

    private val locationSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (locator.permitted) locator.request()
    }

    private fun locationError(message: Int) {
        stopOverlay.location = null
        binding.map.invalidate()
        val settings = when (message) {
            R.string.location_permission -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", requireContext().packageName, null))
            R.string.location_disabled -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            else -> null
        }
        val notice = Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG)
        if (settings != null) {
            notice.setAction(R.string.location_settings) {
                try {
                    locationSettings.launch(settings)
                } catch (_: ActivityNotFoundException) {
                    Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
                }
            }
        }
        notice.show()
    }

    fun onUserInteraction() {
        // A late GPS fix must never move the map after the user starts exploring.
        locator.cancel()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        Configuration.getInstance().apply {
            userAgentValue = requireContext().packageName
            osmdroidBasePath = File(requireContext().cacheDir, "map")
            osmdroidTileCache = File(osmdroidBasePath, "tiles")
        }
        binding = FragmentStopMapBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.map.apply {
            setTileSource(object : OnlineTileSourceBase("ViennaHiDPI", 10, 19, 512, ".jpeg",
                arrayOf("https://mapsneu.wien.gv.at/basemap/bmaphidpi/normal/google3857/")) {
                override fun getTileURLString(index: Long) = baseUrl +
                    "${MapTileIndex.getZoom(index)}/${MapTileIndex.getY(index)}/${MapTileIndex.getX(index)}.jpeg"
            })
            // Keep the same geographic scale and tile count with twice the source resolution.
            setTilesScaledToDpi(true)
            // Keep the colored street layer quiet behind the transit markers.
            overlayManager.tilesOverlay.setColorFilter(ColorMatrixColorFilter(
                ColorMatrix().apply { setSaturation(0.35f) }
            ))
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            setScrollableAreaLimitDouble(mapBounds)
            controller.setZoom(savedInstanceState?.getDouble("zoom") ?: 15.0)
            controller.setCenter(GeoPoint(savedInstanceState?.getDouble("lat") ?: 48.205,
                savedInstanceState?.getDouble("lon") ?: 16.37))
            overlays.add(stopOverlay)
        }
        // The name from when the map was an activity, so the saved choice stays.
        val preferences = requireContext().getSharedPreferences("ui.StopMapActivity", Context.MODE_PRIVATE)
        binding.panPreview.isChecked = preferences.getBoolean("pan_preview", true)
        stopOverlay.previewEnabled = binding.panPreview.isChecked
        binding.panPreview.setOnCheckedChangeListener { _, enabled ->
            stopOverlay.previewEnabled = enabled
            preferences.edit { putBoolean("pan_preview", enabled) }
            if (stopOverlay.stations.isNotEmpty()) updateMapHint()
            binding.map.invalidate()
        }
        binding.locate.setOnClickListener { locator.request() }
        if (savedInstanceState == null && locator.permitted) locator.request()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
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
        viewLifecycleOwner.lifecycleScope.launch {
            val stations = withContext(Dispatchers.Default) {
                StopSearchUtil.allStops().filter {
                    mapBounds.contains(it.latitude, it.longitude)
                }.groupBy { it.stopName }.mapValues { Station(it.value) }
            }
            stopOverlay.stations = stations.values.toList()
            binding.map.invalidate()
            updateMapHint()
            binding.search.setAdapter(ArrayAdapter(requireContext(),
                android.R.layout.simple_dropdown_item_1line, stations.keys.toList()))
            binding.search.setOnItemClickListener { parent, _, position, _ ->
                val name = parent.getItemAtPosition(position) as String
                binding.search.setText("", false)
                hideKeyboard()
                stations[name]?.let(::select)
            }
            stations[savedInstanceState?.getString("station")]?.let {
                select(it, center = false, restoredLine = savedInstanceState?.getString("line"))
            }
        }
    }

    private fun updateMapHint() {
        binding.hint.setText(when {
            stopOverlay.stations.isEmpty() -> R.string.map_no_stops
            stopOverlay.previewEnabled -> R.string.map_hint
            else -> R.string.map_hint_tap
        })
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
        locator.cancel()
        stopOverlay.selected = station
        binding.hint.isVisible = false
        binding.overview.isVisible = true
        binding.overview.scrollTo(0, 0)
        binding.stopName.text = station.name
        binding.status.text = getString(R.string.map_loading)
        binding.rows.removeAllViews()
        binding.map.invalidate()
        if (center) binding.map.controller.animateTo(station.center, maxOf(15.0, binding.map.zoomLevelDouble), 280L)
        filter = restoredLine?.takeIf { it in station.lines }
        var latest: Result<List<DepartureItem>>? = null
        binding.lines.setOnCheckedStateChangeListener(null)
        binding.lines.removeAllViews()
        binding.lineScroll.scrollTo(0, 0)
        binding.lineScroll.isVisible = station.lines.size > 1
        for (line in listOf(null) + station.lines) {
            binding.lines.addView(Chip(requireContext()).apply {
                text = line ?: getString(R.string.all)
                tag = line
                isCheckable = true
                isChecked = line == filter
            })
        }
        binding.lines.setOnCheckedStateChangeListener { group, ids ->
            val selected = ids.firstOrNull() ?: return@setOnCheckedStateChangeListener
            filter = group.findViewById<Chip>(selected).tag as String?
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
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(station.name)
                    .setItems(choices.toTypedArray()) { _, i -> add(platforms[i].rblNumber) }
                    .show()
            }
        }
        departures = viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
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
            if (!viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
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
        time.text = CountdownFormatter.formatCountdown(item.countdown, getString(R.string.now))
    }

    private fun render(result: Result<List<DepartureItem>>) {
        val items = nextDepartures(result.getOrNull().orEmpty())
            .filter { filter == null || it.lineName == filter }
        binding.status.text = when {
            result.isFailure -> getString(R.string.map_unavailable_retrying)
            items.isEmpty() -> getString(R.string.map_preview_empty)
            items.any { it.isCached } -> getString(R.string.map_next_cached)
            else -> getString(R.string.map_next)
        }
        binding.rows.removeAllViews()
        for (item in items) {
            binding.rows.addView(DepartureRowView(requireContext()).apply {
                minimumHeight = (52 * resources.displayMetrics.density).toInt()
                bind(item)
            })
        }
    }

    private fun add(rbl: Int) {
        startActivity(Intent(requireContext(), AddStopActivity::class.java)
            .putExtra(AddStopActivity.EXTRA_RBL, rbl)
            .putExtra(AddStopActivity.EXTRA_LINE, filter))
    }

    override fun onResume() {
        super.onResume()
        binding.map.onResume()
    }

    private fun hideKeyboard() {
        binding.search.clearFocus()
        WindowInsetsControllerCompat(requireActivity().window, binding.root).hide(WindowInsetsCompat.Type.ime())
    }

    override fun onPause() {
        // The keyboard must not stay open over the other tab
        hideKeyboard()
        locator.cancel()
        binding.map.onPause()
        super.onPause()
    }

    override fun onDestroyView() {
        binding.map.onDetach()
        super.onDestroyView()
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
