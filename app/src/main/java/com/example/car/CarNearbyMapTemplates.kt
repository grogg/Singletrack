package com.example.car

import android.Manifest
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.ScreenManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarLocation
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapController
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.core.graphics.drawable.IconCompat
import com.example.R
import com.example.car.CarTemplateHelpers.setCompatHeader
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty

internal object CarNearbyMapTemplates {

    fun buildMainActionStrip(
        carContext: CarContext,
        screenManager: ScreenManager,
        dataSource: CarTrailDataSource,
        selectedDifficulty: TrailDifficulty?,
        loadedTrails: List<Trail>,
        onDifficultySelected: (TrailDifficulty?) -> Unit,
        includeOfflineAction: Boolean = true
    ): ActionStrip {
        val filterIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_car_filter)
        ).setTint(CarColor.DEFAULT).build()
        val ridesIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_car_rides)
        ).setTint(CarColor.DEFAULT).build()

        val filterActionBuilder = Action.Builder()
            .setIcon(filterIcon)
            .setTitle(selectedDifficulty?.label ?: carContext.getString(R.string.car_action_difficulty))
            .setOnClickListener {
                CarTemplateHelpers.safePush(
                    screenManager,
                    CarDifficultyFilterScreen(
                        carContext = carContext,
                        trails = loadedTrails,
                        selectedDifficulty = selectedDifficulty,
                        onDifficultySelected = onDifficultySelected
                    )
                )
            }
        if (selectedDifficulty != null && CarTemplateHelpers.supportsPrimaryActionFlag(carContext)) {
            filterActionBuilder.setFlags(Action.FLAG_PRIMARY)
        }

        // Car App design rules permit at most one label button per template action strip.
        val stripBuilder = ActionStrip.Builder()
            .addAction(filterActionBuilder.build())
        if (includeOfflineAction) {
            val offlineIcon = CarIcon.Builder(
                IconCompat.createWithResource(carContext, R.drawable.ic_car_offline)
            ).setTint(CarColor.DEFAULT).build()
            stripBuilder.addAction(
                Action.Builder()
                    .setIcon(offlineIcon)
                    .setOnClickListener {
                        CarTemplateHelpers.safePush(
                            screenManager,
                            CarOfflineRegionsScreen(carContext, dataSource)
                        )
                    }
                    .build()
            )
        }
        return stripBuilder
            .addAction(
                Action.Builder()
                    .setIcon(ridesIcon)
                    .setOnClickListener {
                        CarTemplateHelpers.safePush(
                            screenManager,
                            CarRecentRidesScreen(carContext, dataSource)
                        )
                    }
                    .build()
            )
            .build()
    }

    fun buildMapController(
        carContext: CarContext,
        renderer: CarTrailMapSurfaceRenderer,
        onRecenterUserLocation: () -> Unit = renderer::recenterOnUserLocation
    ): MapController {
        val zoomInIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_car_zoom_in)
        ).setTint(CarColor.DEFAULT).build()
        val zoomOutIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_car_zoom_out)
        ).setTint(CarColor.DEFAULT).build()
        val recenterIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_car_recenter)
        ).setTint(CarColor.DEFAULT).build()

        val mapActionStrip = ActionStrip.Builder()
            .addAction(Action.PAN)
            .addAction(
                Action.Builder()
                    .setIcon(recenterIcon)
                    .setOnClickListener(onRecenterUserLocation)
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(zoomInIcon)
                    .setOnClickListener { renderer.zoomBy(1.0f) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(zoomOutIcon)
                    .setOnClickListener { renderer.zoomBy(-1.0f) }
                    .build()
            )
            .build()

        return MapController.Builder()
            .setMapActionStrip(mapActionStrip)
            .build()
    }

    fun buildLoadingMapTemplate(
        carContext: CarContext,
        renderer: CarTrailMapSurfaceRenderer?,
        actionStrip: ActionStrip,
        canShowLocationDot: Boolean,
        title: CharSequence = carContext.getString(R.string.car_title_nearby_trails),
        startHeaderAction: Action = Action.APP_ICON,
        onRecenterUserLocation: () -> Unit = { renderer?.recenterOnUserLocation() }
    ): Template {
        if (renderer != null) {
            val loadingList = ListTemplate.Builder()
                .setCompatHeader(
                    carContext = carContext,
                    title = title,
                    startHeaderAction = startHeaderAction
                )
                .setLoading(true)
                .build()
            return MapWithContentTemplate.Builder()
                .setContentTemplate(loadingList)
                .setActionStrip(actionStrip)
                .setMapController(buildMapController(carContext, renderer, onRecenterUserLocation))
                .build()
        }

        return PlaceListMapTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(startHeaderAction)
            .setActionStrip(actionStrip)
            .setCurrentLocationEnabled(canShowLocationDot)
            .setLoading(true)
            .build()
    }

    fun buildLoadedMapTemplate(
        carContext: CarContext,
        screenManager: ScreenManager,
        loaded: CarTrailFeed.Loaded,
        filteredTrails: List<Trail>,
        selectedTrailKey: String?,
        selectedDifficulty: TrailDifficulty?,
        isLoading: Boolean,
        unit: MeasurementUnit,
        renderer: CarTrailMapSurfaceRenderer?,
        actionStrip: ActionStrip,
        canShowLocationDot: Boolean,
        onRefresh: () -> Unit,
        onSelectTrail: (Trail) -> Unit,
        startHeaderAction: Action = Action.APP_ICON,
        onRecenterUserLocation: () -> Unit = { renderer?.recenterOnUserLocation() }
    ): Template {
        val baseTitle = loaded.originLabel.trim().ifBlank {
            carContext.getString(R.string.car_title_nearby_trails)
        }
        val title = selectedDifficulty?.let { "$baseTitle • ${it.label}" } ?: baseTitle
        val emptyMessage = if (selectedDifficulty != null) {
            carContext.getString(R.string.car_empty_filtered_trails, selectedDifficulty.label)
        } else {
            carContext.getString(R.string.car_empty_nearby_trails)
        }

        if (renderer != null) {
            val refreshIcon = CarIcon.Builder(
                IconCompat.createWithResource(carContext, R.drawable.ic_car_refresh)
            ).setTint(CarColor.DEFAULT).build()
            val refreshAction = Action.Builder()
                .setIcon(refreshIcon)
                .setOnClickListener(onRefresh)
                .build()

            val listBuilder = ListTemplate.Builder()
                .setCompatHeader(
                    carContext = carContext,
                    title = title,
                    startHeaderAction = startHeaderAction,
                    endAction = refreshAction
                )

            if (isLoading) {
                listBuilder.setLoading(true)
            } else {
                val itemList = CarTemplateHelpers.buildTrailMapListItemList(
                    carContext = carContext,
                    trails = filteredTrails,
                    selectedTrailKey = selectedTrailKey,
                    unit = unit,
                    emptyMessage = emptyMessage,
                    onTrailClicked = { trail ->
                        if (trail.osmKey != selectedTrailKey) {
                            onSelectTrail(trail)
                        } else {
                            CarTemplateHelpers.safePush(
                                screenManager,
                                CarTrailDetailScreen(carContext, trail, unit)
                            )
                        }
                    }
                )
                listBuilder.setSingleList(itemList)
            }

            return MapWithContentTemplate.Builder()
                .setContentTemplate(listBuilder.build())
                .setActionStrip(actionStrip)
                .setMapController(buildMapController(carContext, renderer, onRecenterUserLocation))
                .build()
        }

        val builder = PlaceListMapTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(startHeaderAction)
            .setActionStrip(actionStrip)
            .setCurrentLocationEnabled(canShowLocationDot)
            .setOnContentRefreshListener(onRefresh)

        if (isLoading) {
            return builder.setLoading(true).build()
        }

        val itemList = CarTemplateHelpers.buildTrailPlaceItemList(
            carContext = carContext,
            trails = filteredTrails,
            unit = unit,
            emptyMessage = emptyMessage,
            onTrailSelected = { trail ->
                CarTemplateHelpers.safePush(
                    screenManager,
                    CarTrailDetailScreen(carContext, trail, unit)
                )
            }
        )
        if (CarTemplateHelpers.isValidCoordinate(loaded.originLat, loaded.originLon)) {
            val anchor = Place.Builder(CarLocation.create(loaded.originLat, loaded.originLon))
                .setMarker(
                    PlaceMarker.Builder()
                        .setColor(CarColor.SECONDARY)
                        .build()
                )
                .build()
            builder.setAnchor(anchor)
        }

        return builder
            .setItemList(itemList)
            .build()
    }

    fun buildPermissionMessageTemplate(
        carContext: CarContext,
        screenManager: ScreenManager,
        dataSource: CarTrailDataSource,
        onPermissionGranted: () -> Unit
    ): Template {
        val allowActionBuilder = Action.Builder()
            .setTitle(carContext.getString(R.string.car_action_grant_location))
            .setOnClickListener(
                ParkedOnlyOnClickListener.create {
                    runCatching {
                        carContext.requestPermissions(
                            listOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        ) { approvedPermissions, _ ->
                            if (approvedPermissions.isNotEmpty()) {
                                onPermissionGranted()
                            } else {
                                runCatching {
                                    CarToast.makeText(
                                        carContext,
                                        carContext.getString(R.string.car_permission_phone_hint),
                                        CarToast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }.onFailure {
                        runCatching {
                            CarToast.makeText(
                                carContext,
                                carContext.getString(R.string.car_permission_phone_hint),
                                CarToast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            )
        if (CarTemplateHelpers.supportsPrimaryActionFlag(carContext)) {
            allowActionBuilder.setFlags(Action.FLAG_PRIMARY)
        }
        return MessageTemplate.Builder(carContext.getString(R.string.car_location_permission_message))
            .setCompatHeader(carContext, carContext.getString(R.string.app_name), Action.APP_ICON)
            .addAction(allowActionBuilder.build())
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_offline))
                    .setOnClickListener {
                        CarTemplateHelpers.safePush(
                            screenManager,
                            CarOfflineRegionsScreen(carContext, dataSource)
                        )
                    }
                    .build()
            )
            .build()
    }

    fun buildStatusMessageTemplate(
        carContext: CarContext,
        screenManager: ScreenManager,
        dataSource: CarTrailDataSource,
        message: String,
        onRefresh: () -> Unit
    ): Template {
        val safeMessage = message.trim().ifBlank {
            carContext.getString(R.string.car_location_unavailable_message)
        }
        val refreshActionBuilder = Action.Builder()
            .setTitle(carContext.getString(R.string.car_action_refresh))
            .setOnClickListener(onRefresh)
        if (CarTemplateHelpers.supportsPrimaryActionFlag(carContext)) {
            refreshActionBuilder.setFlags(Action.FLAG_PRIMARY)
        }
        return MessageTemplate.Builder(safeMessage)
            .setCompatHeader(carContext, carContext.getString(R.string.app_name), Action.APP_ICON)
            .addAction(refreshActionBuilder.build())
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_offline))
                    .setOnClickListener {
                        CarTemplateHelpers.safePush(
                            screenManager,
                            CarOfflineRegionsScreen(carContext, dataSource)
                        )
                    }
                    .build()
            )
            .build()
    }
}
