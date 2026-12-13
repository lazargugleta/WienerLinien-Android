package com.wienerlinien.app.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.view.MotionEvent
import android.view.animation.AnimationUtils
import kotlinx.coroutines.flow.MutableStateFlow
import com.wienerlinien.app.util.StopSearchUtil.StopSearchResult
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay

internal class Station(val platforms: List<StopSearchResult>) {
    var expansion = 0f
    val name = platforms.first().stopName
    val center = GeoPoint(platforms.map { it.latitude }.average(), platforms.map { it.longitude }.average())
    val lines = platforms.flatMap { it.lines.split(", ") }.filter { it.isNotBlank() }.distinct()
    private val primary = lines.firstOrNull() ?: "•"
    val label = if (lines.size > 1) "$primary+" else primary
    val color = VehicleBadgeHelper.getLineColor(primary)
}

internal class StopMapOverlay(
    private val density: Float,
    private val select: (Station) -> Unit,
    private val positionPreview: (Int, Int) -> Unit
) : Overlay() {
    var stations = emptyList<Station>()
    var selected: Station? = null
    var location: GeoPoint? = null
    val hovered = MutableStateFlow<Station?>(null)
    var previewEnabled = true
        set(value) {
            field = value
            if (!value) hovered.value = null
        }
    private var lastFrame = 0L
    private val point = Point()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    override fun draw(canvas: Canvas, map: MapView, shadow: Boolean) {
        if (shadow) return
        val projection = map.projection
        val bounds = projection.boundingBox
        val zoom = map.zoomLevelDouble
        val now = AnimationUtils.currentAnimationTimeMillis()
        val step = (now - lastFrame).coerceIn(0L, 32L) / 160f
        lastFrame = now
        val current = hovered.value
        val findNearest = previewEnabled && selected == null && zoom >= 13
        var nearest: Station? = null
        var best = Float.POSITIVE_INFINITY
        var currentDistance = Float.POSITIVE_INFINITY
        var animating = false

        location?.let {
            projection.toPixels(it, point)
            val x = point.x.toFloat()
            val y = point.y.toFloat()
            paint.color = 0x332169EF
            canvas.drawCircle(x, y, 18 * density, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(x, y, 9 * density, paint)
            paint.color = 0xFF2169EF.toInt()
            canvas.drawCircle(x, y, 6.5f * density, paint)
        }

        // Reuse the visible marker pass. No second projection or sorting during a fling.
        for (station in stations) {
            if (station === selected || !bounds.contains(station.center)) {
                station.expansion = 0f
                continue
            }
            projection.toPixels(station.center, point)
            if (findNearest) {
                val dx = point.x - map.width / 2f
                val dy = point.y - map.height / 2f
                val distance = dx * dx + dy * dy
                if (station === current) currentDistance = distance
                if (distance < best) {
                    best = distance
                    nearest = station
                }
            }
            if (station === current || station.expansion > 0f) {
                val target = if (station === current && selected == null) 1f else 0f
                station.expansion += (target - station.expansion).coerceIn(-step, step)
                if (station.expansion != target) animating = true
            }
            if (station !== current || !currentDistance.isFinite()) drawMarker(canvas, station, zoom, false)
        }
        if (current != null && currentDistance.isFinite()) {
            if (keepFocus(currentDistance, best, density)) nearest = current
            projection.toPixels(current.center, point)
            drawMarker(canvas, current, zoom, false)
            if (current === nearest) positionPreview(point.x, point.y)
        }
        if (nearest !== current) hovered.value = nearest
        if (animating || nearest !== current) map.postInvalidateOnAnimation()
        selected?.let {
            projection.toPixels(it.center, point)
            drawMarker(canvas, it, zoom, true)
        }
    }

    private fun drawMarker(canvas: Canvas, station: Station, zoom: Double, active: Boolean) {
        val x = point.x.toFloat()
        val y = point.y.toFloat()
        val base = when {
            zoom >= 15 -> 15f
            zoom >= 13 -> 6f
            else -> 3f
        }
        val progress = 1f - (1f - station.expansion) * (1f - station.expansion)
        val radius = density * if (active) 19f else base + (21f - base) * progress
        if (!active && progress > 0f) {
            paint.color = station.color
            paint.alpha = (60 * progress).toInt()
            canvas.drawCircle(x, y, radius + 7 * density * progress, paint)
        }
        if (active) {
            paint.color = Color.BLACK
            canvas.drawCircle(x, y, radius + 5 * density, paint)
        }
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, radius + 2 * density, paint)
        paint.color = station.color
        canvas.drawCircle(x, y, radius, paint)
        if (radius >= 14 * density) {
            paint.color = Color.WHITE
            paint.textSize = (if (station.label.length > 3) 9 else 11) * density * (1 + 0.18f * progress)
            canvas.drawText(station.label, x, y + paint.textSize * 0.35f, paint)
        }
    }

    override fun onSingleTapConfirmed(event: MotionEvent, map: MapView): Boolean {
        val projection = map.projection
        var distance = 24 * density * 24 * density
        var nearest: Station? = null
        for (station in stations) {
            projection.toPixels(station.center, point)
            val dx = point.x - event.x
            val dy = point.y - event.y
            val squared = dx * dx + dy * dy
            if (squared <= distance) {
                distance = squared
                nearest = station
            }
        }
        nearest ?: return false
        if (map.zoomLevelDouble < 13) {
            map.controller.animateTo(nearest.center, 15.0, 300L)
        } else {
            select(nearest)
        }
        return true
    }
}

// A few dp of tolerance prevents flicker on the boundary between two stops.
internal fun keepFocus(currentSquared: Float, bestSquared: Float, density: Float): Boolean =
    kotlin.math.sqrt(currentSquared) <= kotlin.math.sqrt(bestSquared) + 4f * density
