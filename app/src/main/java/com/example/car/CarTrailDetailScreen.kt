package com.example.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import com.example.R
import com.example.car.CarTemplateHelpers.setCompatHeader
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.Trail
import com.example.ui.components.FormatUtils

class CarTrailDetailScreen(
    carContext: CarContext,
    private val trail: Trail,
    private val measurementUnit: MeasurementUnit
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val trailTitle = trail.name.trim().ifBlank { "MTB Trail" }
        val difficultyText = buildString {
            append("${trail.difficulty.label} (${trail.difficulty.shortLabel})")
            trail.rawDifficultyTag?.trim()?.takeIf { it.isNotBlank() }?.let { tag ->
                append(" • $tag")
            }
        }
        val safeDistanceMiles = trail.distanceFromUserMiles.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val safeLengthMiles = trail.lengthMiles?.takeIf { it.isFinite() && it > 0.0 }
        val distanceText = buildString {
            append(FormatUtils.formatDistance(safeDistanceMiles, measurementUnit))
            val cardinal = trail.bearingCardinal.trim()
            if (cardinal.isNotBlank()) {
                append(" $cardinal")
            }
            safeLengthMiles?.let { length ->
                append(" • Trail ${FormatUtils.formatDistance(length, measurementUnit)}")
            }
        }
        val terrainText = buildString {
            append(trail.surface.trim().ifBlank { "Natural singletrack" })
            trail.elevationGainFeet?.takeIf { it > 0 }?.let { gain ->
                append(" • ${FormatUtils.formatElevation(gain, measurementUnit, prefix = "+")} climb")
            }
            trail.oneway?.trim()?.takeIf { it.isNotBlank() && !it.equals("no", ignoreCase = true) }?.let { oneway ->
                append(" • Oneway: $oneway")
            }
        }
        val areaText = listOfNotNull(
            trail.networkName?.trim()?.takeIf { it.isNotBlank() },
            trail.operatorName?.trim()?.takeIf { it.isNotBlank() },
            if (trail.isOfflineCached) "Saved offline" else null
        ).joinToString(" • ").ifBlank {
            if (trail.isDesignatedMtb) "Designated MTB trailhead" else "Trailhead coordinates"
        }

        val paneBuilder = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle("Difficulty")
                    .addText(difficultyText)
                    .build()
            )
            .addRow(
                Row.Builder()
                    .setTitle("Distance & Length")
                    .addText(distanceText)
                    .build()
            )
            .addRow(
                Row.Builder()
                    .setTitle("Surface & Climb")
                    .addText(terrainText)
                    .build()
            )
            .addRow(
                Row.Builder()
                    .setTitle("Trail System")
                    .addText(areaText)
                    .build()
            )

        if (CarTemplateHelpers.isValidCoordinate(trail.centerLat, trail.centerLon)) {
            val actionBuilder = Action.Builder()
                .setTitle(carContext.getString(R.string.car_action_drive_to_trailhead))
                .setBackgroundColor(CarColor.PRIMARY)
                .setOnClickListener {
                    CarTemplateHelpers.navigateToTrailhead(
                        carContext = carContext,
                        lat = trail.centerLat,
                        lon = trail.centerLon,
                        label = trailTitle
                    )
                }
            if (CarTemplateHelpers.supportsPrimaryActionFlag(carContext)) {
                actionBuilder.setFlags(Action.FLAG_PRIMARY)
            }
            paneBuilder.addAction(actionBuilder.build())
        }

        return PaneTemplate.Builder(paneBuilder.build())
            .setCompatHeader(carContext, trailTitle, Action.BACK)
            .build()
    }
}
