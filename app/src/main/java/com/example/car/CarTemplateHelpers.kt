package com.example.car

import android.content.Intent
import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarLocation
import androidx.car.app.model.Distance
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Metadata
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Row
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import com.example.R
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.ui.components.FormatUtils

internal object CarTemplateHelpers {

    private fun supportsHeaderApi(carContext: CarContext): Boolean =
        runCatching { carContext.carAppApiLevel >= 5 }.getOrDefault(false)

    fun supportsPrimaryActionFlag(carContext: CarContext): Boolean =
        runCatching { carContext.carAppApiLevel >= 4 }.getOrDefault(false)

    fun buildCompatHeader(
        title: CharSequence,
        startHeaderAction: Action,
        endAction: Action? = null
    ): Header = Header.Builder()
        .setTitle(title)
        .setStartHeaderAction(startHeaderAction)
        .apply {
            if (endAction != null) {
                addEndHeaderAction(endAction)
            }
        }
        .build()

    fun MessageTemplate.Builder.setCompatHeader(
        carContext: CarContext,
        title: CharSequence,
        startHeaderAction: Action
    ): MessageTemplate.Builder = apply {
        if (supportsHeaderApi(carContext)) {
            setHeader(buildCompatHeader(title, startHeaderAction))
        } else {
            @Suppress("DEPRECATION")
            setTitle(title)
            @Suppress("DEPRECATION")
            setHeaderAction(startHeaderAction)
        }
    }

    fun ListTemplate.Builder.setCompatHeader(
        carContext: CarContext,
        title: CharSequence,
        startHeaderAction: Action,
        endAction: Action? = null
    ): ListTemplate.Builder = apply {
        if (supportsHeaderApi(carContext)) {
            setHeader(buildCompatHeader(title, startHeaderAction, endAction))
        } else {
            @Suppress("DEPRECATION")
            setTitle(title)
            @Suppress("DEPRECATION")
            setHeaderAction(startHeaderAction)
        }
    }

    fun PaneTemplate.Builder.setCompatHeader(
        carContext: CarContext,
        title: CharSequence,
        startHeaderAction: Action
    ): PaneTemplate.Builder = apply {
        if (supportsHeaderApi(carContext)) {
            setHeader(buildCompatHeader(title, startHeaderAction))
        } else {
            @Suppress("DEPRECATION")
            setTitle(title)
            @Suppress("DEPRECATION")
            setHeaderAction(startHeaderAction)
        }
    }

    private const val DEFAULT_LIST_LIMIT = 6
    private const val MAX_SAFE_LIST_LIMIT = 20

    fun isValidCoordinate(lat: Double, lon: Double): Boolean {
        return lat.isFinite() &&
            lon.isFinite() &&
            lat in -90.0..90.0 &&
            lon in -180.0..180.0
    }

    fun safePush(screenManager: ScreenManager, nextScreen: Screen) {
        runCatching {
            val top = screenManager.top
            if (top::class != nextScreen::class) {
                screenManager.push(nextScreen)
            }
        }
    }

    fun resolveContentLimit(carContext: CarContext, contentLimitType: Int): Int {
        return runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(contentLimitType)
        }.getOrDefault(DEFAULT_LIST_LIMIT).coerceIn(1, MAX_SAFE_LIST_LIMIT)
    }

    fun buildTrailMapListItemList(
        carContext: CarContext,
        trails: List<Trail>,
        selectedTrailKey: String?,
        unit: MeasurementUnit,
        emptyMessage: String,
        onTrailClicked: (Trail) -> Unit
    ): ItemList {
        val builder = ItemList.Builder()
        val validTrails = trails.filter { isValidCoordinate(it.centerLat, it.centerLon) }
        if (validTrails.isEmpty()) {
            builder.setNoItemsMessage(emptyMessage.ifBlank { "No trails found." })
            return builder.build()
        }

        val maxItems = resolveContentLimit(carContext, ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val pinCompat = IconCompat.createWithResource(carContext, R.drawable.ic_car_trail_pin)
        val selectedHint = carContext.getString(R.string.car_selected_trail_hint)

        validTrails.take(maxItems).forEach { trail ->
            val trailTitle = trail.name.trim().ifBlank { "MTB Trail" }
            val isSelected = trail.osmKey == selectedTrailKey
            val distanceLine = buildDistanceSummaryLine(trail, unit)
            val tintColor = if (isSelected) CarColor.PRIMARY else difficultyCarColor(trail.difficulty)
            val rowIcon = CarIcon.Builder(pinCompat)
                .setTint(tintColor)
                .build()

            val rowBuilder = Row.Builder()
                .setTitle(trailTitle)
                .setImage(rowIcon, Row.IMAGE_TYPE_ICON)
                .addText(distanceLine)
                .setOnClickListener { onTrailClicked(trail) }

            if (isSelected) {
                rowBuilder.addText(selectedHint)
                rowBuilder.setBrowsable(true)
            } else {
                val secondaryDetails = buildSecondaryDetailLine(trail, unit)
                if (secondaryDetails.isNotBlank()) {
                    rowBuilder.addText(secondaryDetails)
                }
            }

            builder.addItem(rowBuilder.build())
        }
        return builder.build()
    }

    fun buildTrailPlaceItemList(
        carContext: CarContext,
        trails: List<Trail>,
        unit: MeasurementUnit,
        emptyMessage: String,
        onTrailSelected: (Trail) -> Unit
    ): ItemList {
        val builder = ItemList.Builder()
        val validTrails = trails.filter { isValidCoordinate(it.centerLat, it.centerLon) }
        if (validTrails.isEmpty()) {
            builder.setNoItemsMessage(emptyMessage.ifBlank { "No trails found." })
            return builder.build()
        }

        val maxItems = resolveContentLimit(carContext, ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST)
        validTrails.take(maxItems).forEachIndexed { index, trail ->
            val trailTitle = trail.name.trim().ifBlank { "MTB Trail" }
            val distanceLine = buildDistanceSummaryLine(trail, unit)
            val marker = PlaceMarker.Builder()
                .setLabel((index + 1).toString().take(3))
                .setColor(difficultyCarColor(trail.difficulty))
                .build()
            val place = Place.Builder(CarLocation.create(trail.centerLat, trail.centerLon))
                .setMarker(marker)
                .build()
            val metadata = Metadata.Builder()
                .setPlace(place)
                .build()

            val rowBuilder = Row.Builder()
                .setTitle(trailTitle)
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
        val safeLengthMiles = trail.lengthMiles?.takeIf { it.isFinite() && it > 0.0 }
        val lengthPart = safeLengthMiles?.let { length ->
            " • ${FormatUtils.formatDistance(length, unit, decimals = 1)}"
        }.orEmpty()
        val suffix = " • ${trail.difficulty.label}$lengthPart"
        val text = SpannableString("d$suffix")

        val safeMiles = trail.distanceFromUserMiles.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val distanceValue = FormatUtils.distanceValue(safeMiles, unit)
            .takeIf { it.isFinite() && it >= 0.0 }
            ?: 0.0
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
            val surface = trail.surface.trim()
            if (surface.isNotBlank()) {
                add(surface)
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
        if (!isValidCoordinate(lat, lon)) {
            runCatching {
                CarToast.makeText(
                    carContext,
                    carContext.getString(R.string.car_navigation_unavailable_toast),
                    CarToast.LENGTH_LONG
                ).show()
            }
            return
        }
        val safeLabel = label.trim().ifBlank { "MTB Trailhead" }
        val geoUri = "geo:$lat,$lon?q=$lat,$lon(${android.net.Uri.encode(safeLabel)})".toUri()
        val navIntent = Intent(CarContext.ACTION_NAVIGATE, geoUri)
        val launched = runCatching {
            carContext.startCarApp(navIntent)
        }.isSuccess
        if (!launched) {
            runCatching {
                CarToast.makeText(
                    carContext,
                    carContext.getString(R.string.car_navigation_unavailable_toast),
                    CarToast.LENGTH_LONG
                ).show()
            }
        }
    }
}
