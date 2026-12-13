package com.wienerlinien.app.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.view.MotionEvent
import com.wienerlinien.app.util.StopSearchUtil.StopSearchResult
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay

internal class Station(val platforms: List<StopSearchResult>) {
    val name = platforms.first().stopName
    val center = GeoPoint(platforms.map { it.latitude }.average(), platforms.map { it.longitude }.average())
    val lines = platforms.flatMap { it.lines.split(", ") }.filter { it.isNotBlank() }.distinct()
    private val primary = lines.firstOrNull() ?: "•"
    val label = if (lines.size > 1) "$primary+" else primary
    val color = VehicleBadgeHelper.getLineColor(primary)
}

internal class StopMapOverlay(
    private val density: Float,
    private val select: (Station) -> Unit
) : Overlay() {
    var stations = emptyList<Station>()
    var selected: Station? = null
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
        for (station in stations) {
            if (station === selected || !bounds.contains(station.center)) continue
            projection.toPixels(station.center, point)
            drawMarker(canvas, station, zoom, false)
        }
        selected?.let {
            projection.toPixels(it.center, point)
            drawMarker(canvas, it, zoom, true)
        }
    }

    private fun drawMarker(canvas: Canvas, station: Station, zoom: Double, active: Boolean) {
        val x = point.x.toFloat()
        val y = point.y.toFloat()
        val label = active || zoom >= 15
        val radius = density * when {
            active -> 19
            label -> 15
            zoom >= 13 -> 6
            else -> 3
        }
        if (active) {
            paint.color = Color.BLACK
            canvas.drawCircle(x, y, radius + 5 * density, paint)
        }
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, radius + 2 * density, paint)
        paint.color = station.color
        canvas.drawCircle(x, y, radius, paint)
        if (label) {
            paint.color = Color.WHITE
            paint.textSize = (if (station.label.length > 3) 9 else 11) * density
            canvas.drawText(station.label, x, y + 4 * density, paint)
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
