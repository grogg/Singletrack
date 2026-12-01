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
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.Trail
import com.example.ui.components.FormatUtils

class CarTrailDetailScreen(
    carContext: CarContext,
    private val trail: Trail,
    private val measurementUnit: MeasurementUnit
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val difficultyText = buildString {
            append("${trail.difficulty.label} (${trail.difficulty.shortLabel})")
            trail.rawDifficultyTag?.takeIf { it.isNotBlank() }?.let { tag ->
                append(" • $tag")
            }
        }
        val distanceText = buildString {
            append(FormatUtils.formatDistance(trail.distanceFromUserMiles, measurementUnit))
            append(" ${trail.bearingCardinal}")
            trail.lengthMiles?.let { length ->
                append(" • Trail ${FormatUtils.formatDistance(length, measurementUnit)}")
            }
        }
        val terrainText = buildString {
            append(trail.surface.ifBlank { "Natural singletrack" })
            trail.elevationGainFeet?.takeIf { it > 0 }?.let { gain ->
                append(" • ${FormatUtils.formatElevation(gain, measurementUnit, prefix = "+")} climb")
            }
            trail.oneway?.takeIf { it.isNotBlank() && !it.equals("no", ignoreCase = true) }?.let { oneway ->
                append(" • Oneway: $oneway")
            }
        }
        val areaText = listOfNotNull(
            trail.networkName?.takeIf { it.isNotBlank() },
            trail.operatorName?.takeIf { it.isNotBlank() },
            if (trail.isOfflineCached) "Saved offline" else null
        ).joinToString(" • ").ifBlank {
            if (trail.isDesignatedMtb) "Designated MTB trailhead" else "Trailhead coordinates"
        }

        val pane = Pane.Builder()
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
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_drive_to_trailhead))
                    .setBackgroundColor(CarColor.PRIMARY)
                    .setFlags(Action.FLAG_PRIMARY)
                    .setOnClickListener {
                        CarTemplateHelpers.navigateToTrailhead(
                            carContext = carContext,
                            lat = trail.centerLat,
                            lon = trail.centerLon,
                            label = trail.name
                        )
                    }
                    .build()
            )
            .build()

        return PaneTemplate.Builder(pane)
            .setTitle(trail.name)
            .setHeaderAction(Action.BACK)
            .build()
    }
}
