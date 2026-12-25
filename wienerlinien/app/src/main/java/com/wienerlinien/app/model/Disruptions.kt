package com.wienerlinien.app.model

import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale

// Categories of trafficInfoList
private const val CATEGORY_LIFT = 1
private const val CATEGORY_STOP_NOTICE = 3
private const val OUT_OF_SERVICE = "außer Betrieb"
private val BROKEN_NOW = Regex("außer Betrieb|Störung bekannt", RegexOption.IGNORE_CASE)

val TrafficInfoItem.isLift: Boolean
    get() = categoryId == CATEGORY_LIFT

/** One incident can have several entries. They share the parent name. */
val TrafficInfoItem.incidentKey: String
    get() = parentName ?: name ?: title.orEmpty()

/** The notices to show on the card of a stop, with lifts last. */
fun disruptionsForStop(
    items: List<TrafficInfoItem>,
    rbl: Int,
    lines: Collection<String>,
    now: Long = System.currentTimeMillis()
): List<TrafficInfoItem> = items.filter { item ->
    // Lifts and stop notices name their lines too, but only matter at their own stops
    val stopOnly = item.isLift || item.categoryId == CATEGORY_STOP_NOTICE
    val matches = item.relatedStops?.contains(rbl) == true || (!stopOnly && item.concernsLine(lines))
    matches && item.isActive(now)
}.sortedBy { it.isLift }

/** The incidents that are worth a notification: active disruptions on the lines of the saved stops. */
fun disruptionAlerts(
    items: List<TrafficInfoItem>,
    stops: List<SavedStop>,
    now: Long = System.currentTimeMillis()
): List<TrafficInfoItem> = items.filter { item ->
    !item.isLift && item.categoryId != CATEGORY_STOP_NOTICE && item.isActive(now) && stops.any { stop ->
        val lines = stop.lineName?.takeIf { it.isNotBlank() }?.let { listOf(it) } ?: stop.servedLines()
        if (lines.isEmpty() || item.relatedLines.isNullOrEmpty()) {
            item.relatedStops?.contains(stop.rblNumber) == true
        } else {
            item.concernsLine(lines)
        }
    }
}.distinctBy { it.incidentKey }

fun SavedStop.servedLines(): List<String> =
    platformLines?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

private fun TrafficInfoItem.concernsLine(lines: Collection<String>): Boolean =
    relatedLines?.any { related -> lines.any { it.equals(related, ignoreCase = true) } } == true

private fun TrafficInfoItem.isActive(now: Long): Boolean {
    val start = parseTime(time?.start)
    val end = parseTime(time?.end)
    val current = (start == null || start <= now) && (end == null || now <= end)
    if (!isLift) return current
    // A lift can be out now and also have a later maintenance window. Then only the reason tells about now.
    return attributes?.status == OUT_OF_SERVICE &&
        (current || attributes.reason?.contains(BROKEN_NOW) == true)
}

private fun parseTime(value: String?): Long? = try {
    value?.let { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).parse(it)?.time }
} catch (_: ParseException) {
    null
}
