package com.wienerlinien.app.ui

import androidx.core.view.isVisible
import com.wienerlinien.app.R
import com.wienerlinien.app.databinding.PlatformPreviewBinding
import com.wienerlinien.app.model.DepartureRepository

internal suspend fun PlatformPreviewBinding.loadDepartures(repository: DepartureRepository, rbl: Int) {
    previewDeparturesContainer.removeAllViews()
    previewProgress.isVisible = true
    previewStatus.isVisible = true
    previewStatus.setText(R.string.preview_loading)

    val result = repository.fetchDepartures(listOf(rbl))
    previewProgress.isVisible = false
    val departures = result.getOrNull().orEmpty()
    when {
        result.isFailure -> previewStatus.setText(R.string.preview_unavailable)
        departures.isEmpty() -> previewStatus.setText(R.string.preview_empty)
        departures.any { it.isCached } -> previewStatus.setText(R.string.preview_cached)
        else -> previewStatus.isVisible = false
    }
    for (departure in departures.take(3)) {
        previewDeparturesContainer.addView(DepartureRowView(root.context).apply { bind(departure) })
    }
}
