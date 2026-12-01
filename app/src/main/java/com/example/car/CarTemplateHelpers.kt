package com.example.car

import android.content.Intent
import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarLocation
import androidx.car.app.model.Distance
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.Metadata
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Row
import androidx.core.net.toUri
import com.example.R
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.ui.components.FormatUtils

internal object CarTemplateHelpers {

    private const val DEFAULT_LIST_LIMIT = 6

    fun resolveContentLimit(carContext: CarContext, contentLimitType: Int): Int {
        return runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(contentLimitType)
        }.getOrDefault(DEFAULT_LIST_LIMIT).coerceAtLeast(1)
    }

    fun buildTrailPlaceItemList(
        carContext: CarContext,
        trails: List<Trail>,
        unit: MeasurementUnit,
        emptyMessage: String,
        onTrailSelected: (Trail) -> Unit
    ): ItemList {
        val builder = ItemList.Builder()
        if (trails.isEmpty()) {
            builder.setNoItemsMessage(emptyMessage)
            return builder.build()
        }

        val maxItems = resolveContentLimit(carContext, ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST)
        trails.take(maxItems).forEachIndexed { index, trail ->
            val distanceLine = buildDistanceSummaryLine(trail, unit)
            val marker = PlaceMarker.Builder()
                .setLabel((index + 1).toString())
                .setColor(difficultyCarColor(trail.difficulty))
                .build()
            val place = Place.Builder(CarLocation.create(trail.centerLat, trail.centerLon))
                .setMarker(marker)
                .build()
            val metadata = Metadata.Builder()
                .setPlace(place)
                .build()

            val rowBuilder = Row.Builder()
                .setTitle(trail.name)
                .addText(distanceLine)
                .setMetadata(metadata)
                .setOnClickListener { onTrailSelected(trail) }

            val secondaryDetails = buildSecondaryDetailLine(trail, unit)
            if (secondaryDetails.isNotBlank()) {
                rowBuilder.addText(secondaryDetails)
            }

            builder.addItem(rowBuilder.build())
        }
        return builder.build()
    }

    fun buildDistanceSummaryLine(trail: Trail, unit: MeasurementUnit): SpannableString {
        val lengthPart = trail.lengthMiles?.let { length ->
            " • ${FormatUtils.formatDistance(length, unit, decimals = 1)}"
        }.orEmpty()
        val suffix = " • ${trail.difficulty.label}$lengthPart"
        val text = SpannableString("d$suffix")

        val distanceValue = FormatUtils.distanceValue(trail.distanceFromUserMiles, unit)
            .coerceAtLeast(0.0)
        val distanceUnit = when (unit) {
            MeasurementUnit.IMPERIAL -> {
                if (distanceValue < 10.0) Distance.UNIT_MILES_P1 else Distance.UNIT_MILES
            }
            MeasurementUnit.METRIC -> {
                if (distanceValue < 10.0) Distance.UNIT_KILOMETERS_P1 else Distance.UNIT_KILOMETERS
            }
        }
        text.setSpan(
            DistanceSpan.create(Distance.create(distanceValue, distanceUnit)),
            0,
            1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return text
    }

    private fun buildSecondaryDetailLine(trail: Trail, unit: MeasurementUnit): String {
        val parts = buildList {
            if (trail.surface.isNotBlank()) {
                add(trail.surface)
            }
            trail.elevationGainFeet?.takeIf { it > 0 }?.let { gain ->
                add(FormatUtils.formatElevation(gain, unit, prefix = "+"))
            }
            if (trail.isOfflineCached) {
                add("Offline")
            }
        }
        return parts.joinToString(" • ")
    }

    fun difficultyCarColor(difficulty: TrailDifficulty): CarColor {
        return when (difficulty) {
            TrailDifficulty.EASY -> CarColor.GREEN
            TrailDifficulty.INTERMEDIATE -> CarColor.BLUE
            TrailDifficulty.ADVANCED -> CarColor.PRIMARY
            TrailDifficulty.EXPERT -> CarColor.RED
            TrailDifficulty.UNRATED -> CarColor.SECONDARY
        }
    }

    fun navigateToTrailhead(
        carContext: CarContext,
        lat: Double,
        lon: Double,
        label: String
    ) {
        val geoUri = "geo:$lat,$lon?q=$lat,$lon(${android.net.Uri.encode(label)})".toUri()
        val navIntent = Intent(CarContext.ACTION_NAVIGATE, geoUri)
        val launched = runCatching {
            carContext.startCarApp(navIntent)
        }.isSuccess
        if (!launched) {
            CarToast.makeText(
                carContext,
                carContext.getString(R.string.car_navigation_unavailable_toast),
                CarToast.LENGTH_LONG
            ).show()
        }
    }
}
