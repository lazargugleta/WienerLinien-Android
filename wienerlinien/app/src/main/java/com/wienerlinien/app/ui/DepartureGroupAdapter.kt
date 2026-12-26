package com.wienerlinien.app.ui

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wienerlinien.app.R
import com.wienerlinien.app.alarm.Reminder
import com.wienerlinien.app.model.DepartureItem
import com.wienerlinien.app.model.SavedStop
import com.wienerlinien.app.model.TrafficInfoItem
import com.wienerlinien.app.model.disruptionsForStop
import com.wienerlinien.app.model.filterDeparturesForStop
import com.wienerlinien.app.model.isLift
import com.wienerlinien.app.model.servedLines

/**
 * Shows one card per saved stop, with up to 4 departure rows inside.
 */
class DepartureGroupAdapter(
    private val onDeleteStop: (SavedStop) -> Unit,
    private val onEditStop: (SavedStop) -> Unit,
    private val onStartDrag: ((RecyclerView.ViewHolder) -> Unit)? = null,
    private val onDepartureClick: ((DepartureItem, SavedStop) -> Unit)? = null,
    private val onToggleCommuteTag: ((SavedStop) -> Unit)? = null,
    private val onCancelReminder: (Reminder) -> Unit = {}
) : RecyclerView.Adapter<DepartureGroupAdapter.StopViewHolder>() {

    private val items = mutableListOf<StopWithDepartures>()
    private var currentDisruptions: List<TrafficInfoItem> = emptyList()
    private var currentReminders: List<Reminder> = emptyList()
    private var isReorderEnabled: Boolean = true

    fun moveItem(fromPosition: Int, toPosition: Int) {
        if (fromPosition !in items.indices || toPosition !in items.indices) return
        if (fromPosition < toPosition) {
            for (i in fromPosition until toPosition) {
                java.util.Collections.swap(items, i, i + 1)
            }
        } else {
            for (i in fromPosition downTo toPosition + 1) {
                java.util.Collections.swap(items, i, i - 1)
            }
        }
        notifyItemMoved(fromPosition, toPosition)
    }

    fun getOrderedStops(): List<SavedStop> = items.map { it.stop }

    enum class DisplayState { FETCHING, NO_DEPARTURES, LINE_NOT_RUNNING, HAS_DATA }

    data class StopWithDepartures(
        val stop: SavedStop,
        val departures: List<DepartureItem>,
        val state: DisplayState
    )

    fun submitData(
        stops: List<SavedStop>,
        deps: Map<Int, List<DepartureItem>>?,
        disruptions: List<TrafficInfoItem> = emptyList(),
        reorderEnabled: Boolean = true,
        reminders: List<Reminder> = emptyList()
    ) {
        currentReminders = reminders
        currentDisruptions = disruptions
        isReorderEnabled = reorderEnabled
        items.clear()
        stops.forEach { stop ->
            if (deps == null) {
                items.add(StopWithDepartures(stop, emptyList(), DisplayState.FETCHING))
            } else {
                val stopDeps = deps[stop.rblNumber]
                if (stopDeps.isNullOrEmpty()) {
                    items.add(StopWithDepartures(stop, emptyList(), DisplayState.NO_DEPARTURES))
                } else {
                    val filtered = filterDeparturesForStop(stopDeps, stop)

                    if (filtered.isEmpty()) {
                        items.add(StopWithDepartures(stop, emptyList(), DisplayState.LINE_NOT_RUNNING))
                    } else {
                        items.add(StopWithDepartures(stop, filtered.take(stop.maxDepartures), DisplayState.HAS_DATA))
                    }
                }
            }
        }
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): StopViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_stop_card, parent, false)
        return StopViewHolder(view)
    }

    override fun onBindViewHolder(holder: StopViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount() = items.size

    inner class StopViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val stopNameText: TextView = view.findViewById(R.id.stopName)
        private val offlineIndicator: TextView = view.findViewById(R.id.offlineIndicator)
        private val homeBadge: TextView = view.findViewById(R.id.homeBadge)
        private val workBadge: TextView = view.findViewById(R.id.workBadge)
        private val rblText: TextView = view.findViewById(R.id.rblNumber)
        private val disruptionBanner: View = view.findViewById(R.id.disruptionBanner)
        private val disruptionText: TextView = view.findViewById(R.id.disruptionText)
        private val dep1: DepartureRowView = view.findViewById(R.id.dep1)
        private val dep2: DepartureRowView = view.findViewById(R.id.dep2)
        private val dep3: DepartureRowView = view.findViewById(R.id.dep3)
        private val dep4: DepartureRowView = view.findViewById(R.id.dep4)
        private val noDataText: TextView = view.findViewById(R.id.noDataText)
        private val deleteBtn: MaterialButton = view.findViewById(R.id.deleteBtn)
        private val dragHandle: View = view.findViewById(R.id.dragHandle)

        private val depViews get() = listOf(dep1, dep2, dep3, dep4)

        fun bind(data: StopWithDepartures) {
            val stop = data.stop
            val departures = data.departures
            val isSavedStop = stop.id > 0

            itemView.setOnClickListener { onEditStop(stop) }
            itemView.setOnLongClickListener {
                onToggleCommuteTag?.invoke(stop)
                true
            }

            // Only show drag handle in full All-Stops view on saved stops
            val showDrag = isReorderEnabled && isSavedStop
            dragHandle.visibility = if (showDrag) View.VISIBLE else View.GONE
            if (showDrag) {
                dragHandle.setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> onStartDrag?.invoke(this@StopViewHolder)
                        MotionEvent.ACTION_UP -> v.performClick()
                    }
                    // Consume the touch, or holding the handle also long-presses the card
                    true
                }
            } else {
                dragHandle.setOnTouchListener(null)
            }

            // Hide delete button on temporary unsaved nearby stops
            deleteBtn.visibility = if (isSavedStop) View.VISIBLE else View.GONE
            deleteBtn.setOnClickListener(if (isSavedStop) View.OnClickListener { onDeleteStop(stop) } else null)

            // Stop label: custom label > stop name
            stopNameText.text = stop.customLabel?.takeIf { it.isNotBlank() } ?: stop.stopName

            // Commute Badges (Home & Work - independent flags, both or multiple can be active)
            homeBadge.visibility = if (stop.isHome) View.VISIBLE else View.GONE
            workBadge.visibility = if (stop.isWork) View.VISIBLE else View.GONE
            homeBadge.setOnClickListener { onToggleCommuteTag?.invoke(stop) }
            workBadge.setOnClickListener { onToggleCommuteTag?.invoke(stop) }

            // Offline cache indicator
            val isOffline = departures.any { it.isCached }
            if (isOffline && departures.isNotEmpty()) {
                offlineIndicator.visibility = View.VISIBLE
                val updatedTime = departures.map { it.cachedAtMillis }.maxOrNull() ?: 0L
                offlineIndicator.text = if (updatedTime > 0) {
                    itemView.context.getString(R.string.offline_since, CountdownFormatter.formatUpdatedTime(updatedTime))
                } else {
                    itemView.context.getString(R.string.offline)
                }
            } else {
                offlineIndicator.visibility = View.GONE
            }

            val details = mutableListOf<String>()
            // First, because a long list of lines cuts off the end
            if (stop.walkMinutes > 0) {
                details.add(itemView.context.getString(R.string.walk_format, stop.walkMinutes))
            }
            if (!stop.platformLines.isNullOrBlank()) {
                details.add(itemView.context.getString(R.string.lines_format, stop.platformLines))
            }
            details.add("Steig ${stop.direction ?: "?"} (RBL ${stop.rblNumber})")
            rblText.text = details.joinToString(" · ")

            // Service Disruptions / Alerts matching this stop or its lines
            val stopLines = stop.servedLines() + listOfNotNull(stop.lineName) + departures.map { it.lineName }
            val matchingDisruptions = disruptionsForStop(currentDisruptions, stop.rblNumber, stopLines)
            if (matchingDisruptions.isNotEmpty()) {
                val primary = matchingDisruptions.first()
                val baseTitle = disruptionTitle(primary)
                disruptionBanner.visibility = View.VISIBLE
                disruptionText.text = if (matchingDisruptions.size > 1) {
                    itemView.context.getString(R.string.alert_more, baseTitle, matchingDisruptions.size - 1)
                } else {
                    baseTitle
                }
                disruptionBanner.setOnClickListener {
                    val context = itemView.context
                    val fullMessage = matchingDisruptions.joinToString("\n\n") { item ->
                        val header = disruptionTitle(item)
                        val body = disruptionBody(item)
                        if (matchingDisruptions.size > 1 && header != body) "• $header\n$body" else body
                    }
                    val dialogTitle = when {
                        matchingDisruptions.size > 1 -> context.getString(R.string.alert_multiple, matchingDisruptions.size)
                        // Stop notices repeat their title as the text
                        baseTitle == fullMessage -> context.getString(R.string.alert_single)
                        else -> baseTitle
                    }
                    MaterialAlertDialogBuilder(context)
                        .setTitle(dialogTitle)
                        .setMessage(fullMessage)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            } else {
                disruptionBanner.visibility = View.GONE
                disruptionBanner.setOnClickListener(null)
            }

            // Handle display states
            when (data.state) {
                DisplayState.FETCHING -> {
                    depViews.forEach {
                        it.visibility = View.GONE
                        it.setOnClickListener(null)
                    }
                    noDataText.visibility = View.VISIBLE
                    noDataText.text = itemView.context.getString(R.string.fetching_departures)
                }
                DisplayState.NO_DEPARTURES -> {
                    depViews.forEach {
                        it.visibility = View.GONE
                        it.setOnClickListener(null)
                    }
                    noDataText.visibility = View.VISIBLE
                    noDataText.text = itemView.context.getString(R.string.no_departures_stop)
                }
                DisplayState.LINE_NOT_RUNNING -> {
                    depViews.forEach {
                        it.visibility = View.GONE
                        it.setOnClickListener(null)
                    }
                    noDataText.visibility = View.VISIBLE
                    noDataText.text = if (!stop.lineName.isNullOrBlank()) {
                        itemView.context.getString(R.string.line_not_running, stop.lineName)
                    } else {
                        itemView.context.getString(R.string.no_matching_departures)
                    }
                }
                DisplayState.HAS_DATA -> {
                    noDataText.visibility = View.GONE
                    depViews.forEachIndexed { index, view ->
                        if (index < departures.size) {
                            val dep = departures[index]
                            view.visibility = View.VISIBLE
                            view.bind(dep)
                            view.showReminder(currentReminders.firstOrNull { it.isFor(dep) }, onCancelReminder)
                            // Dim departures that leave before the user can walk to the stop
                            val tooLate = dep.countdown < stop.walkMinutes
                            view.alpha = if (tooLate) 0.45f else 1f
                            ViewCompat.setStateDescription(
                                view,
                                if (tooLate) itemView.context.getString(R.string.walk_too_late) else null
                            )
                            view.setOnClickListener {
                                onDepartureClick?.invoke(dep, stop)
                            }
                        } else {
                            view.visibility = View.GONE
                            view.setOnClickListener(null)
                        }
                    }
                }
            }
        }

        private fun disruptionTitle(item: TrafficInfoItem): String {
            val title = item.title?.takeIf { it.isNotBlank() } ?: item.description?.takeIf { it.isNotBlank() }
            return when {
                title == null -> itemView.context.getString(R.string.alert_default_title)
                item.isLift -> itemView.context.getString(R.string.lift_out_of_service, title)
                else -> title
            }
        }

        private fun disruptionBody(item: TrafficInfoItem): String {
            val details = item.attributes.takeIf { item.isLift }
            val period = if (details?.outFrom != null && details.outUntil != null) {
                itemView.context.getString(R.string.lift_period, details.outFrom, details.outUntil)
            } else {
                null
            }
            return listOfNotNull(item.description, details?.reason, period).filter { it.isNotBlank() }
                .joinToString("\n")
                .ifEmpty { itemView.context.getString(R.string.alert_default_body) }
        }
    }
}
