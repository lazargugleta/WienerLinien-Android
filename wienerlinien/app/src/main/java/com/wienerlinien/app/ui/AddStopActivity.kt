package com.wienerlinien.app.ui

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.wienerlinien.app.R
import com.wienerlinien.app.databinding.ActivityAddStopBinding
import com.wienerlinien.app.departureRepository
import com.wienerlinien.app.model.SavedStop
import com.wienerlinien.app.util.StopSearchUtil
import com.wienerlinien.app.widget.DepartureWidgetProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AddStopActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_LINE = "EXTRA_LINE"
        const val EXTRA_RBL = "EXTRA_RBL"
        const val EXTRA_STOP_ID = "EXTRA_STOP_ID"
        const val EXTRA_PRESELECT_HOME = "EXTRA_PRESELECT_HOME"
        const val EXTRA_PRESELECT_WORK = "EXTRA_PRESELECT_WORK"
    }

    private lateinit var binding: ActivityAddStopBinding
    private lateinit var searchAdapter: StopSearchAdapter
    private val repository get() = departureRepository

    private var selectedRbl: Int? = null
    private var selectedStopName: String = ""
    private var selectedPlatform: String? = null
    private var selectedServedLines: String? = null
    private var editingStopId: Int? = null
    private var editingStopSortOrder: Int = 0
    private var editingStopAddedAt: Long? = null
    private var searchJob: Job? = null
    private var previewJob: Job? = null
    private var isUpdatingFromSelection = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAddStopBinding.inflate(layoutInflater)
        setContentView(binding.root)

        editingStopId = intent.getIntExtra(EXTRA_STOP_ID, -1).takeIf { it != -1 }

        setupToolbar()
        setupSearchResults()
        setupSearchInput()
        setupLineFilterWatcher()
        setupSaveButton()
        if (editingStopId != null) binding.saveBtn.text = getString(R.string.save_changes)
        if (savedInstanceState?.containsKey("selection") == true) return

        if (editingStopId != null) {
            loadStopForEditing(editingStopId!!)
        } else {
            val rbl = intent.getIntExtra(EXTRA_RBL, -1)
            if (rbl > 0) lifecycleScope.launch {
                val stop = StopSearchUtil.allStops().find { it.rblNumber == rbl } ?: return@launch
                onStopPicked(rbl, stop.stopName, intent.getStringExtra(EXTRA_LINE), null, stop.platform, stop.lines)
            }
            binding.chipHomeProfile.isChecked = intent.getBooleanExtra(EXTRA_PRESELECT_HOME, false)
            binding.chipWorkProfile.isChecked = intent.getBooleanExtra(EXTRA_PRESELECT_WORK, false)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (editingStopId != null && editingStopAddedAt == null) return
        outState.putInt("selection", selectedRbl ?: 0)
        outState.putString("name", selectedStopName)
        outState.putString("platform", selectedPlatform)
        outState.putString("lines", selectedServedLines)
        outState.putInt("order", editingStopSortOrder)
        editingStopAddedAt?.let { outState.putLong("addedAt", it) }
    }

    override fun onRestoreInstanceState(state: Bundle) {
        super.onRestoreInstanceState(state)
        if (!state.containsKey("selection")) return
        editingStopSortOrder = state.getInt("order")
        editingStopAddedAt = state.getLong("addedAt").takeIf { it > 0 }
        val rbl = state.getInt("selection")
        if (rbl > 0) {
            onStopPicked(rbl, state.getString("name").orEmpty(), binding.lineNameInput.text?.toString(),
                null, state.getString("platform"), state.getString("lines"))
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = if (editingStopId != null) getString(R.string.edit_stop) else getString(R.string.add_stop)
        binding.toolbar.setNavigationOnClickListener { finish() }
    }

    private fun loadStopForEditing(id: Int) {
        lifecycleScope.launch {
            val stop = repository.getAllStopsOnce().find { it.id == id } ?: return@launch
            editingStopSortOrder = stop.sortOrder
            editingStopAddedAt = stop.addedAt

            onStopPicked(stop.rblNumber, stop.stopName, stop.lineName, stop.customLabel, stop.direction, stop.platformLines)

            // Set max departures
            when (stop.maxDepartures) {
                1 -> binding.departureCountGroup.check(R.id.btnCount1)
                2 -> binding.departureCountGroup.check(R.id.btnCount2)
                4 -> binding.departureCountGroup.check(R.id.btnCount4)
                else -> binding.departureCountGroup.check(R.id.btnCount3)
            }

            binding.chipHomeProfile.isChecked = stop.isHome
            binding.chipWorkProfile.isChecked = stop.isWork
            if (stop.walkMinutes > 0) binding.walkMinutesInput.setText(stop.walkMinutes.toString())
        }
    }

    private fun onStopPicked(rbl: Int, name: String, line: String?, label: String?, platform: String?, servedLines: String? = null) {
        searchJob?.cancel()
        binding.searchProgress.visibility = View.GONE
        binding.noResultsText.visibility = View.GONE
        isUpdatingFromSelection = true
        selectedRbl = rbl
        selectedStopName = name
        selectedPlatform = platform
        selectedServedLines = servedLines
        binding.searchInput.setText(name)
        binding.selectedStopCard.visibility = View.VISIBLE
        binding.selectedStopName.text = name

        binding.selectedPlatformBadge.text = if (!platform.isNullOrBlank()) {
            "Steig $platform · RBL $rbl"
        } else {
            "RBL $rbl"
        }

        val details = mutableListOf<String>()
        if (!servedLines.isNullOrBlank()) {
            details.add(getString(R.string.lines_format, servedLines))
        }
        details.add("Steig ${platform ?: "?"} (RBL $rbl)")
        binding.selectedRbl.text = details.joinToString(" · ")

        binding.searchResultsList.visibility = View.GONE
        binding.saveConfig.visibility = View.VISIBLE

        binding.lineNameInput.setText(line.orEmpty())
        if (label != null) binding.customLabelInput.setText(label)

        val linesList = servedLines?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        renderLineChips(linesList, line)
        previewJob?.cancel()
        previewJob = lifecycleScope.launch { binding.preview.loadDepartures(repository, rbl) }

        isUpdatingFromSelection = false
    }

    private fun renderLineChips(lines: List<String>, activeFilter: String?) {
        val container = binding.selectedLineChipsContainer
        container.removeAllViews()
        val d = resources.displayMetrics.density

        if (lines.isEmpty()) {
            binding.linesHeading.visibility = View.GONE
            container.visibility = View.GONE
            return
        }

        binding.linesHeading.visibility = View.VISIBLE
        container.visibility = View.VISIBLE

        // 1. "All Lines" chip
        val isAllSelected = activeFilter.isNullOrBlank()
        val allChip = TextView(this).apply {
            text = getString(R.string.all_lines)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(
                if (isAllSelected) ContextCompat.getColor(this@AddStopActivity, R.color.white)
                else ContextCompat.getColor(this@AddStopActivity, R.color.text_primary)
            )
            background = GradientDrawable().apply {
                cornerRadius = 8f * d
                if (isAllSelected) {
                    setColor(ContextCompat.getColor(this@AddStopActivity, R.color.accent))
                } else {
                    setColor(ContextCompat.getColor(this@AddStopActivity, R.color.separator))
                }
            }
            val padH = (12f * d).toInt()
            val padV = (6f * d).toInt()
            setPadding(padH, padV, padH, padV)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (8f * d).toInt()
            }
            layoutParams = lp
            setOnClickListener {
                binding.lineNameInput.setText("")
                renderLineChips(lines, "")
            }
        }
        container.addView(allChip)

        // 2. Specific Line chips
        for (line in lines) {
            val isLineSelected = activeFilter?.equals(line, ignoreCase = true) == true
            val lineColor = VehicleBadgeHelper.getLineColor(line)
            val chip = TextView(this).apply {
                text = line
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(ContextCompat.getColor(this@AddStopActivity, R.color.white))
                background = GradientDrawable().apply {
                    cornerRadius = 8f * d
                    setColor(lineColor)
                    if (isLineSelected) {
                        setStroke((2.5f * d).toInt(), ContextCompat.getColor(this@AddStopActivity, R.color.text_primary))
                    }
                }
                val padH = (12f * d).toInt()
                val padV = (6f * d).toInt()
                setPadding(padH, padV, padH, padV)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (8f * d).toInt()
                }
                layoutParams = lp
                setOnClickListener {
                    binding.lineNameInput.setText(line)
                    renderLineChips(lines, line)
                }
            }
            container.addView(chip)
        }
    }

    private fun setupLineFilterWatcher() {
        binding.lineNameInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingFromSelection) return
                val currentFilter = s?.toString()?.trim()
                val linesList = selectedServedLines?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                renderLineChips(linesList, currentFilter)
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
    }

    private fun setupSearchResults() {
        searchAdapter = StopSearchAdapter { result ->
            binding.searchInput.clearFocus()
            WindowInsetsControllerCompat(window, binding.root).hide(WindowInsetsCompat.Type.ime())
            onStopPicked(result.rblNumber, result.stopName, null, null, result.platform, result.lines)
        }

        binding.searchResultsList.apply {
            layoutManager = LinearLayoutManager(this@AddStopActivity)
            adapter = searchAdapter
        }
    }

    private fun setupSearchInput() {
        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingFromSelection) return

                val query = s?.toString() ?: return
                searchJob?.cancel()
                binding.searchProgress.visibility = View.GONE
                binding.searchResultsList.visibility = View.GONE
                binding.noResultsText.visibility = View.GONE
                if (query.trim().length < 2) return
                searchJob = lifecycleScope.launch {
                    delay(250)
                    binding.searchProgress.visibility = View.VISIBLE
                    val results = StopSearchUtil.searchStops(query)
                    binding.searchProgress.visibility = View.GONE
                    searchAdapter.submitList(results)
                    binding.searchResultsList.visibility = if (results.isEmpty()) View.GONE else View.VISIBLE
                    binding.noResultsText.visibility = if (results.isEmpty()) View.VISIBLE else View.GONE
                }
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (isUpdatingFromSelection) return

                // Clear selection if user starts typing again
                if (selectedRbl != null) {
                    previewJob?.cancel()
                    selectedRbl = null
                    binding.selectedStopCard.visibility = View.GONE
                    binding.saveConfig.visibility = View.GONE
                }
            }
        })
    }

    private fun setupSaveButton() {
        binding.saveBtn.setOnClickListener {
            val rbl = selectedRbl ?: run {
                Toast.makeText(this, getString(R.string.select_stop_first), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val lineName = binding.lineNameInput.text?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }

            val customLabel = binding.customLabelInput.text?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }

            val maxDeps = when (binding.departureCountGroup.checkedButtonId) {
                R.id.btnCount1 -> 1
                R.id.btnCount2 -> 2
                R.id.btnCount4 -> 4
                else -> 3
            }

            val isHome = binding.chipHomeProfile.isChecked
            val isWork = binding.chipWorkProfile.isChecked

            val stop = SavedStop(
                id = editingStopId ?: 0,
                rblNumber = rbl,
                stopName = selectedStopName,
                lineName = lineName,
                lineType = null,  // Detected dynamically from API
                direction = selectedPlatform,
                platformLines = selectedServedLines,
                customLabel = customLabel,
                maxDepartures = maxDeps,
                sortOrder = editingStopSortOrder,
                isHome = isHome,
                isWork = isWork,
                walkMinutes = binding.walkMinutesInput.text?.toString()?.toIntOrNull() ?: 0,
                addedAt = editingStopAddedAt ?: System.currentTimeMillis()
            )

            binding.saveBtn.isEnabled = false
            lifecycleScope.launch {
                try {
                    if (editingStopId != null) {
                        repository.updateStop(stop)
                    } else {
                        val next = (repository.getAllStopsOnce().maxOfOrNull { it.sortOrder } ?: -1) + 1
                        repository.saveStop(stop.copy(sortOrder = next))
                    }
                } catch (e: android.database.sqlite.SQLiteException) {
                    binding.saveBtn.isEnabled = true
                    Toast.makeText(this@AddStopActivity, getString(R.string.stop_save_failed), Toast.LENGTH_LONG).show()
                    return@launch
                }
                val message = if (editingStopId != null) getString(R.string.stop_updated) else getString(R.string.stop_added)
                Toast.makeText(this@AddStopActivity, message, Toast.LENGTH_SHORT).show()
                DepartureWidgetProvider.updateAllWidgets(this@AddStopActivity, forceRefresh = false)
                finish()
            }
        }
    }
}
