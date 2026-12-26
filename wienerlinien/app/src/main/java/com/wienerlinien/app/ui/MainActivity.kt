package com.wienerlinien.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.app.ActivityCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.wienerlinien.app.BuildConfig
import com.wienerlinien.app.R
import com.wienerlinien.app.alarm.DepartureAlarmManager
import com.wienerlinien.app.alarm.DisruptionAlertWorker
import com.wienerlinien.app.alarm.Reminder
import com.wienerlinien.app.alarm.ReminderStore
import com.wienerlinien.app.alarm.SpokenReminder
import com.wienerlinien.app.databinding.ActivityMainBinding
import com.wienerlinien.app.model.DepartureItem
import com.wienerlinien.app.model.SavedStop
import com.wienerlinien.app.update.AppUpdateManager
import com.wienerlinien.app.update.UpdateDialogHelper
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var adapter: DepartureGroupAdapter
    private lateinit var itemTouchHelper: ItemTouchHelper
    private var isDragging = false
    private val updateManager by lazy { AppUpdateManager(this) }

    private val locator = StopLocator(this, { this }, { location ->
        viewModel.searchNearbyStops(location.latitude, location.longitude)
    }, { message ->
        Snackbar.make(binding.pages, message, Snackbar.LENGTH_LONG).show()
        if (message == R.string.location_permission) binding.chipAll.isChecked = true
    })

    // Pending departure reminder if waiting for Android 13+ notification permission
    private var pendingAlarmRequest: Pair<DepartureItem, SavedStop>? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingAlarmRequest
        pendingAlarmRequest = null
        if (granted && pending != null) {
            showDepartureReminderDialog(pending.first, pending.second)
        } else if (!granted) {
            Snackbar.make(binding.pages, getString(R.string.notification_permission_needed), Snackbar.LENGTH_LONG).show()
        }
    }

    private val alertPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            setDisruptionAlerts(true)
        } else {
            Snackbar.make(binding.pages, getString(R.string.disruption_alerts_permission), Snackbar.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupRecyclerView()
        setupObservers()
        setupClickListeners()
        setupTabs()

        checkAppUpdate(isManual = false)
    }

    private fun setupTabs() {
        onBackPressedDispatcher.addCallback(this, backToStops)
        binding.tabs.setOnItemSelectedListener { item ->
            backToStops.isEnabled = item.itemId == R.id.mapTab
            showTab(item.itemId)
            true
        }
        // A second tap on the open tab changes nothing
        binding.tabs.setOnItemReselectedListener { }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        // After a rotation the tab bar restores its selection without telling the listener
        if (isMapOpen) {
            backToStops.isEnabled = true
            showTab(R.id.mapTab)
        }
    }

    private val backToStops = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            binding.tabs.selectedItemId = R.id.stopsTab
        }
    }

    private val isMapOpen get() = binding.tabs.selectedItemId == R.id.mapTab

    private val mapFragment get() = supportFragmentManager.findFragmentById(R.id.mapPage) as? StopMapFragment

    private fun showTab(tab: Int) {
        val showMap = tab == R.id.mapTab
        binding.stopsPage.isVisible = !showMap
        // Invisible, not gone: the map needs its size to keep its position
        binding.mapPage.isInvisible = !showMap
        if (showMap) {
            locator.cancel()
            viewModel.stopAutoRefresh()
        } else if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            viewModel.startAutoRefresh()
        }

        val current = mapFragment
        val map = current ?: if (showMap) StopMapFragment() else return
        supportFragmentManager.beginTransaction().apply {
            if (current == null) add(R.id.mapPage, map)
            // Pauses the map while its tab is closed
            setMaxLifecycle(map, if (showMap) Lifecycle.State.RESUMED else Lifecycle.State.STARTED)
        }.commitNow()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        mapFragment?.onUserInteraction()
    }

    private fun setupRecyclerView() {
        adapter = DepartureGroupAdapter(
            onDeleteStop = { stop -> deleteStopWithUndo(stop) },
            onEditStop = { stop ->
                if (stop.id > 0) {
                    val intent = Intent(this, AddStopActivity::class.java).apply {
                        putExtra(AddStopActivity.EXTRA_STOP_ID, stop.id)
                    }
                    startActivity(intent)
                } else {
                    // Temporary nearby stop: save cleanly without distance suffix in customLabel
                    viewModel.saveStop(stop.copy(id = 0, customLabel = null))
                    Snackbar.make(binding.pages, getString(R.string.stop_added_snackbar, stop.stopName), Snackbar.LENGTH_SHORT).show()
                }
            },
            onStartDrag = { holder ->
                if (viewModel.currentFilter.value == MainViewModel.FilterMode.ALL) {
                    itemTouchHelper.startDrag(holder)
                }
            },
            onDepartureClick = { dep, stop ->
                showDepartureReminderDialog(dep, stop)
            },
            onToggleCommuteTag = { stop ->
                showCommuteTagDialog(stop)
            },
            onCancelReminder = { reminder -> cancelReminderWithUndo(reminder) }
        )

        val touchCallback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val fromPos = viewHolder.bindingAdapterPosition
                val toPos = target.bindingAdapterPosition
                if (fromPos != RecyclerView.NO_POSITION && toPos != RecyclerView.NO_POSITION) {
                    adapter.moveItem(fromPos, toPos)
                }
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    isDragging = true
                    viewHolder?.itemView?.let { view ->
                        view.alpha = 0.85f
                        view.scaleX = 1.02f
                        view.scaleY = 1.02f
                    }
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                isDragging = false
                viewHolder.itemView.let { view ->
                    view.alpha = 1.0f
                    view.scaleX = 1.0f
                    view.scaleY = 1.0f
                }
                if (viewModel.currentFilter.value == MainViewModel.FilterMode.ALL) {
                    viewModel.reorderStops(adapter.getOrderedStops())
                }
            }

            override fun isLongPressDragEnabled(): Boolean = false
        }

        itemTouchHelper = ItemTouchHelper(touchCallback)
        itemTouchHelper.attachToRecyclerView(binding.recyclerView)

        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
            setHasFixedSize(false)
        }
    }

    private fun deleteStopWithUndo(stop: SavedStop) {
        if (stop.id <= 0) return
        viewModel.deleteStop(stop)
        val stopLabel = stop.customLabel?.takeIf { it.isNotBlank() } ?: stop.stopName
        Snackbar.make(binding.pages, getString(R.string.stop_removed_snackbar, stopLabel), Snackbar.LENGTH_LONG)
            .setAction(getString(R.string.undo)) {
                viewModel.saveStop(stop)
            }
            .show()
    }

    private fun setupObservers() {
        viewModel.savedStops.observe(this) { updateListDisplay() }
        viewModel.departures.observe(this) { updateListDisplay() }
        viewModel.currentFilter.observe(this) { updateListDisplay() }
        viewModel.disruptions.observe(this) { updateListDisplay() }
        viewModel.nearbyStops.observe(this) { updateListDisplay() }

        viewModel.isLoading.observe(this) { loading ->
            binding.swipeRefresh.isRefreshing = loading && !isDragging
            binding.refreshBtn.isEnabled = !loading
        }

        // Error banner with retry
        viewModel.error.observe(this) { error ->
            if (error != null) {
                binding.errorBannerContainer.visibility = View.VISIBLE
                binding.errorBannerText.setText(error)
            } else {
                binding.errorBannerContainer.visibility = View.GONE
            }
        }

        viewModel.lastUpdated.observe(this) { timestamp ->
            if (timestamp > 0) {
                val time = CountdownFormatter.formatUpdatedTime(timestamp)
                binding.lastUpdatedText.text = getString(R.string.updated_at, time)
                binding.lastUpdatedText.visibility = View.VISIBLE
            } else {
                binding.lastUpdatedText.visibility = View.GONE
            }
        }
    }

    private fun updateListDisplay() {
        if (isDragging) return
        val filter = viewModel.currentFilter.value ?: MainViewModel.FilterMode.ALL
        val allStops = viewModel.savedStops.value ?: emptyList()
        val departures = viewModel.departures.value
        val disruptions = viewModel.disruptions.value ?: emptyList()

        val displayStops: List<SavedStop> = when (filter) {
            MainViewModel.FilterMode.ALL -> allStops
            MainViewModel.FilterMode.HOME -> allStops.filter { it.isHome }
            MainViewModel.FilterMode.WORK -> allStops.filter { it.isWork }
            MainViewModel.FilterMode.NEARBY -> {
                val nearby = viewModel.nearbyStops.value ?: emptyList()
                nearby.map { nb ->
                    SavedStop(
                        id = -nb.stop.rblNumber,
                        rblNumber = nb.stop.rblNumber,
                        stopName = nb.stop.stopName,
                        lineName = null,
                        lineType = null,
                        direction = nb.stop.platform,
                        platformLines = nb.stop.lines,
                        customLabel = "${nb.stop.stopName} (${nb.distanceMeters}m)",
                        maxDepartures = 3
                    )
                }
            }
        }

        if (displayStops.isEmpty()) {
            binding.emptyState.visibility = View.VISIBLE
            binding.recyclerView.visibility = View.GONE
            when (filter) {
                MainViewModel.FilterMode.HOME -> {
                    binding.emptyStateTitle.text = getString(R.string.empty_home_title)
                    binding.emptyStateSubtitle.text = getString(R.string.empty_home_subtitle)
                    binding.emptyStateAddBtn.text = getString(R.string.empty_home_action)
                }
                MainViewModel.FilterMode.WORK -> {
                    binding.emptyStateTitle.text = getString(R.string.empty_work_title)
                    binding.emptyStateSubtitle.text = getString(R.string.empty_work_subtitle)
                    binding.emptyStateAddBtn.text = getString(R.string.empty_work_action)
                }
                MainViewModel.FilterMode.NEARBY -> {
                    binding.emptyStateTitle.text = getString(R.string.empty_nearby_title)
                    binding.emptyStateSubtitle.text = getString(R.string.empty_nearby_subtitle)
                    binding.emptyStateAddBtn.text = getString(R.string.empty_nearby_action)
                }
                MainViewModel.FilterMode.ALL -> {
                    binding.emptyStateTitle.text = getString(R.string.empty_title)
                    binding.emptyStateSubtitle.text = getString(R.string.empty_subtitle)
                    binding.emptyStateAddBtn.text = getString(R.string.empty_action)
                }
            }
        } else {
            binding.emptyState.visibility = View.GONE
            binding.recyclerView.visibility = View.VISIBLE
        }

        adapter.submitData(
            stops = displayStops,
            deps = departures,
            disruptions = disruptions,
            reorderEnabled = (filter == MainViewModel.FilterMode.ALL),
            reminders = ReminderStore.upcoming(this)
        )
    }

    private fun setupClickListeners() {
        // Filter chip selection
        binding.filterChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            locator.cancel()
            when {
                checkedIds.contains(R.id.chipHome) -> viewModel.setFilterMode(MainViewModel.FilterMode.HOME)
                checkedIds.contains(R.id.chipWork) -> viewModel.setFilterMode(MainViewModel.FilterMode.WORK)
                checkedIds.contains(R.id.chipNearby) -> {
                    viewModel.setFilterMode(MainViewModel.FilterMode.NEARBY)
                    locator.request()
                }
                else -> viewModel.setFilterMode(MainViewModel.FilterMode.ALL)
            }
        }

        // Top Toolbar action buttons
        binding.refreshBtn.setOnClickListener {
            viewModel.manualRefresh()
        }

        binding.addStopBtn.setOnClickListener {
            startActivity(Intent(this, AddStopActivity::class.java))
        }

        // SwipeRefresh
        binding.swipeRefresh.apply {
            setColorSchemeResources(R.color.accent)
            // The list is not a direct child, so report its scroll position. A dragged card must keep the touch.
            setOnChildScrollUpCallback { _, _ -> isDragging || binding.recyclerView.canScrollVertically(-1) }
            setOnRefreshListener {
                viewModel.manualRefresh()
            }
        }

        // Empty state action button
        binding.emptyStateAddBtn.setOnClickListener {
            when (viewModel.currentFilter.value ?: MainViewModel.FilterMode.ALL) {
                MainViewModel.FilterMode.NEARBY -> locator.request()
                MainViewModel.FilterMode.HOME -> startActivity(
                    Intent(this, AddStopActivity::class.java).putExtra(AddStopActivity.EXTRA_PRESELECT_HOME, true)
                )
                MainViewModel.FilterMode.WORK -> startActivity(
                    Intent(this, AddStopActivity::class.java).putExtra(AddStopActivity.EXTRA_PRESELECT_WORK, true)
                )
                MainViewModel.FilterMode.ALL -> startActivity(Intent(this, AddStopActivity::class.java))
            }
        }

        // Error banner retry button
        binding.errorBannerRetry.setOnClickListener {
            viewModel.manualRefresh()
        }

        // More options / Update menu
        binding.menuBtn.setOnClickListener { view ->
            showOptionsMenu(view)
        }
    }

    private fun showCommuteTagDialog(stop: SavedStop) {
        if (stop.id <= 0) {
            // Unsaved nearby stop
            MaterialAlertDialogBuilder(this)
                .setTitle(stop.stopName)
                .setMessage(getString(R.string.save_nearby_message))
                .setPositiveButton(getString(R.string.save_stop)) { _, _ ->
                    viewModel.saveStop(stop.copy(id = 0, customLabel = null))
                    Snackbar.make(binding.pages, getString(R.string.stop_saved_snackbar, stop.stopName), Snackbar.LENGTH_SHORT).show()
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .show()
            return
        }

        val checkedItems = booleanArrayOf(stop.isHome, stop.isWork)
        val options = arrayOf(
            getString(R.string.home_station),
            getString(R.string.work_station)
        )

        MaterialAlertDialogBuilder(this)
            .setTitle(stop.customLabel?.takeIf { it.isNotBlank() } ?: stop.stopName)
            .setMultiChoiceItems(options, checkedItems) { _, which, isChecked ->
                checkedItems[which] = isChecked
            }
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val newIsHome = checkedItems[0]
                val newIsWork = checkedItems[1]
                viewModel.updateStopCommute(stop.id, newIsHome, newIsWork)
                val labels = mutableListOf<String>()
                if (newIsHome) labels.add(getString(R.string.home_chip))
                if (newIsWork) labels.add(getString(R.string.work_chip))
                val msg = if (labels.isNotEmpty()) getString(R.string.commute_set, labels.joinToString(" & ")) else getString(R.string.commute_cleared)
                Snackbar.make(binding.pages, msg, Snackbar.LENGTH_SHORT).show()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun showDepartureReminderDialog(dep: DepartureItem, stop: SavedStop) {
        if (dep.countdown <= 1) {
            Snackbar.make(binding.pages, getString(R.string.arriving_now, dep.lineName, dep.towards), Snackbar.LENGTH_SHORT).show()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                pendingAlarmRequest = dep to stop
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }

        val options = DepartureAlarmManager.reminderOptions(dep.countdown, stop.walkMinutes)
        val labels = options.map {
            getString(if (it == stop.walkMinutes) R.string.reminder_option_walk else R.string.reminder_option, it)
        }.toTypedArray()
        val time = CountdownFormatter.formatClockTime(dep.departureTimeReal, dep.departureTimePlanned, dep.countdown)

        // AlertDialog replaces its option list when setMessage is used.
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.reminder_title, time, dep.lineName, dep.towards))
            .setItems(labels) { _, which ->
                val minutesBefore = options[which]
                val scheduled = DepartureAlarmManager.scheduleDepartureReminder(
                    context = this,
                    lineName = dep.lineName,
                    destination = dep.towards,
                    stopName = stop.stopName,
                    rbl = dep.rbl,
                    countdownMinutes = dep.countdown,
                    departureTimePlanned = dep.departureTimePlanned,
                    minutesBefore = minutesBefore
                )
                if (scheduled) {
                    updateListDisplay()
                    val exact = DepartureAlarmManager.exactAlarmsAllowed(this)
                    Snackbar.make(
                        binding.pages,
                        getString(if (exact) R.string.reminder_set else R.string.reminder_set_inexact, minutesBefore),
                        Snackbar.LENGTH_LONG
                    ).apply {
                        if (!exact) {
                            setTextMaxLines(3)
                            setAction(getString(R.string.allow)) { openExactAlarmSettings() }
                        }
                    }.show()
                } else {
                    Snackbar.make(binding.pages, getString(R.string.reminder_failed), Snackbar.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .apply {
                val spokenMinutes = options.lastOrNull { SpokenReminder.isAvailable(this@MainActivity, dep.lineName, it) }
                if (spokenMinutes != null) {
                    val enabled = SpokenReminder.isEnabled(this@MainActivity)
                    setNeutralButton(getString(if (enabled) R.string.voice_on else R.string.voice_off, SpokenReminder.CREDIT)) { _, _ ->
                        SpokenReminder.setEnabled(this@MainActivity, !enabled)
                        if (!enabled) SpokenReminder.speak(this@MainActivity, dep.lineName, spokenMinutes)
                        showDepartureReminderDialog(dep, stop)
                    }
                }
            }
            .show()
    }

    private fun showRemindersDialog() {
        val reminders = ReminderStore.upcoming(this)
        val dialog = MaterialAlertDialogBuilder(this).setNegativeButton(getString(R.string.close), null)
        if (reminders.isEmpty()) {
            dialog.setTitle(getString(R.string.reminders)).setMessage(getString(R.string.reminders_empty)).show()
            return
        }
        val labels = reminders.map {
            val time = CountdownFormatter.formatUpdatedTime(it.departureMillis)
            getString(R.string.reminder_list_item, time, it.line, it.destination, it.stop, it.minutesBefore)
        }.toTypedArray()
        dialog.setTitle(getString(R.string.reminders_cancel_title))
            .setItems(labels) { _, which -> cancelReminderWithUndo(reminders[which]) }
            .show()
    }

    private fun cancelReminderWithUndo(reminder: Reminder) {
        DepartureAlarmManager.cancel(this, reminder)
        updateListDisplay()
        Snackbar.make(binding.pages, getString(R.string.reminder_cancelled), Snackbar.LENGTH_LONG)
            .setAction(getString(R.string.undo)) {
                DepartureAlarmManager.schedule(this, reminder)
                updateListDisplay()
            }
            .show()
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
            )
        } catch (_: ActivityNotFoundException) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }
    }

    private fun checkAppUpdate(isManual: Boolean) {
        lifecycleScope.launch {
            if (isManual) {
                Snackbar.make(binding.pages, getString(R.string.update_checking), Snackbar.LENGTH_SHORT).show()
            } else if (!updateManager.shouldCheckAutomatically()) {
                return@launch
            }

            val result = updateManager.checkForUpdate()
            result.onSuccess { updateInfo ->
                if (updateInfo != null) {
                    UpdateDialogHelper.showUpdateDialog(
                        this@MainActivity,
                        lifecycleScope,
                        updateInfo,
                        updateManager
                    )
                } else if (isManual) {
                    Snackbar.make(
                        binding.pages,
                        getString(R.string.update_current, BuildConfig.VERSION_NAME),
                        Snackbar.LENGTH_SHORT
                    ).show()
                }
            }
            result.onFailure { error ->
                if (isManual) {
                    Snackbar.make(
                        binding.pages,
                        getString(R.string.update_check_failed, error.message),
                        Snackbar.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showOptionsMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 3, 0, getString(R.string.reminders))
        popup.menu.add(0, 4, 0, getString(R.string.disruption_alerts)).apply {
            isCheckable = true
            isChecked = DisruptionAlertWorker.isEnabled(this@MainActivity)
        }
        popup.menu.add(0, 1, 1, getString(R.string.menu_check_updates))
        popup.menu.add(0, 2, 2, getString(R.string.menu_update_settings))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    checkAppUpdate(isManual = true)
                    true
                }
                2 -> {
                    showUpdateSettingsDialog()
                    true
                }
                3 -> {
                    showRemindersDialog()
                    true
                }
                4 -> {
                    toggleDisruptionAlerts()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun toggleDisruptionAlerts() {
        val enable = !DisruptionAlertWorker.isEnabled(this)
        if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            alertPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            setDisruptionAlerts(enable)
        }
    }

    private fun setDisruptionAlerts(enabled: Boolean) {
        DisruptionAlertWorker.setEnabled(this, enabled)
        val message = if (enabled) R.string.disruption_alerts_on else R.string.disruption_alerts_off
        Snackbar.make(binding.pages, getString(message), Snackbar.LENGTH_LONG).show()
    }

    private fun showUpdateSettingsDialog() {
        val input = EditText(this).apply {
            setText(updateManager.getUpdateUrl())
            setSelection(text.length)
            hint = getString(R.string.update_url_hint)
        }

        val container = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(input)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.update_url_title))
            .setMessage(getString(R.string.update_url_message))
            .setView(container)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val newUrl = input.text.toString().trim()
                if (newUrl.isNotBlank() && !AppUpdateManager.isValidHttpUrl(newUrl)) {
                    Snackbar.make(binding.pages, getString(R.string.update_url_invalid), Snackbar.LENGTH_LONG).show()
                } else {
                    updateManager.setUpdateUrl(newUrl.ifBlank { null })
                    Snackbar.make(binding.pages, getString(R.string.update_url_saved), Snackbar.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton(getString(R.string.update_url_reset)) { _, _ ->
                updateManager.setUpdateUrl(null)
                Snackbar.make(binding.pages, getString(R.string.update_url_reset_done), Snackbar.LENGTH_SHORT).show()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        if (!isMapOpen) viewModel.startAutoRefresh()
    }

    override fun onPause() {
        super.onPause()
        viewModel.stopAutoRefresh()
        locator.cancel()
    }
}
