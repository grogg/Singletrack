package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.car.app.CarContext
import androidx.car.app.OnDoneCallback
import androidx.car.app.ScreenManager
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.TemplateWrapper
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.serialization.Bundleable
import androidx.car.app.serialization.Bundler
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestCarContext
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.example.car.CarNearbyTrailsScreen
import com.example.car.CarOfflineRegionTrailsScreen
import com.example.car.CarOfflineRegionsScreen
import com.example.car.CarRecentRidesScreen
import com.example.car.CarRideDetailScreen
import com.example.car.CarTrailDataSource
import com.example.car.CarTrailDetailScreen
import com.example.car.CarTrailFeed
import com.example.car.CarTrailMapSurfaceRenderer
import com.example.car.DefaultCarTrailDataSource
import com.example.car.SingletrackCarAppService
import com.example.car.SingletrackCarSession
import com.example.data.repository.WebMercatorUtils
import com.example.data.local.AppPreferences
import com.example.data.local.CachedTrailEntity
import com.example.data.local.OfflineRegionEntity
import com.example.data.local.SingletrackDatabase
import com.example.data.location.DeviceLocationResult
import com.example.data.location.LocationProvider
import com.example.data.location.RideNotificationSnapshot
import com.example.domain.model.GeoPoint
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.OfflineRegion
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SingletrackCarAppRobolectricTest {

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppPreferences(context).loadOfflineMapsByDefault = false
        AppPreferences(context).defaultOfflineRegionId = null
        runBlocking {
            val dao = SingletrackDatabase.getInstance(context).offlineTrailDao()
            dao.getAllRegionsOnce().forEach { region ->
                dao.deleteTrailsForRegion(region.id)
                dao.deleteRegionById(region.id)
            }
        }
    }

    @Test
    fun `manifest declares Android Auto CarAppService, POI category, MAP_TEMPLATES, and metadata`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(
                    (PackageManager.GET_PERMISSIONS or
                        PackageManager.GET_SERVICES or
                        PackageManager.GET_META_DATA).toLong()
                )
            )
        } else {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_PERMISSIONS or
                    PackageManager.GET_SERVICES or
                    PackageManager.GET_META_DATA
            )
        }

        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(requestedPermissions.contains("androidx.car.app.MAP_TEMPLATES"))
        assertTrue(requestedPermissions.contains("androidx.car.app.ACCESS_SURFACE"))

        val appMetaData = pkgInfo.applicationInfo?.metaData
        assertNotNull(appMetaData)
        assertEquals(
            R.xml.automotive_app_desc,
            appMetaData?.getInt("com.google.android.gms.car.application")
        )
        assertEquals(1, appMetaData?.getInt("androidx.car.app.minCarApiLevel"))
        assertEquals(
            R.style.SingletrackCarTheme,
            appMetaData?.getInt("androidx.car.app.theme")
        )

        val carService = pkgInfo.services.orEmpty().firstOrNull {
            it.name == SingletrackCarAppService::class.java.name
        }
        assertNotNull("Expected SingletrackCarAppService in manifest", carService)
        assertTrue(carService!!.exported)

        val resolveIntent = Intent("androidx.car.app.CarAppService").apply {
            `package` = context.packageName
            addCategory("androidx.car.app.category.POI")
        }
        @Suppress("DEPRECATION")
        val resolved = context.packageManager.queryIntentServices(resolveIntent, 0)
        assertTrue(
            "Expected CarAppService POI intent-filter to resolve",
            resolved.any { it.serviceInfo.name == SingletrackCarAppService::class.java.name }
        )
    }

    @Test
    fun `car app service creates host validator and session`() {
        val service = Robolectric.setupService(SingletrackCarAppService::class.java)
        val validator = service.createHostValidator()
        assertNotNull(validator)
        val session = service.onCreateSession()
        assertTrue(session is SingletrackCarSession)
    }

    @Test
    fun `session creates nearby trails screen and renders MapWithContentTemplate`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val trailWithOutline = sampleTrailWithGeometry(
            key = "way/1",
            name = "Amasa Back",
            difficulty = TrailDifficulty.ADVANCED,
            points = listOf(
                GeoPoint(38.5450, -109.5900),
                GeoPoint(38.5520, -109.5820),
                GeoPoint(38.5600, -109.5750)
            )
        )
        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.Loaded(
                originLabel = "Moab, UT",
                originLat = 38.5733,
                originLon = -109.5498,
                trails = listOf(trailWithOutline),
                isFromOfflineCache = false,
                hasLiveLocation = true
            ),
            locationPermissionGranted = true
        )
        val session = SingletrackCarSession { fakeDataSource }
        val sessionController = SessionController(session, testCarContext, Intent())
        sessionController.moveToState(Lifecycle.State.RESUMED)

        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val topScreen = testCarContext.getCarService(ScreenManager::class.java).top
        assertTrue(topScreen is CarNearbyTrailsScreen)

        ScreenController(topScreen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val template = topScreen.onGetTemplate()
        assertTrue(
            "Expected MapWithContentTemplate, got ${template::class.simpleName}",
            template is MapWithContentTemplate
        )
        val mapTemplate = template as MapWithContentTemplate
        assertNotNull(mapTemplate.mapController)
        assertNotNull(mapTemplate.actionStrip)
        val contentList = mapTemplate.contentTemplate as ListTemplate
        assertEquals("Moab, UT", contentList.header?.title?.toString())
        assertFalse(contentList.isLoading)
        assertEquals(1, contentList.singleList?.items?.size)
        val row = contentList.singleList?.items?.first() as Row
        assertEquals("Amasa Back", row.title?.toString())
        assertTrue(
            row.texts.any {
                it.toString() == context.getString(R.string.car_selected_trail_hint)
            }
        )
        assertBundlerRoundTrip(mapTemplate)
    }

    @Test
    fun `missing location permission shows Allow Location and Offline actions when no offline trails exist`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val screen = CarNearbyTrailsScreen(
            testCarContext,
            FakeCarTrailDataSource(
                nearbyFeed = CarTrailFeed.PermissionMissing,
                locationPermissionGranted = false
            )
        )
        val controller = ScreenController(screen)
        controller.moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val template = screen.onGetTemplate()
        assertTrue(template is MessageTemplate)
        val msg = template as MessageTemplate
        assertTrue(msg.actions.any { it.title?.toString() == context.getString(R.string.car_action_grant_location) })
        assertTrue(msg.actions.any { it.title?.toString() == context.getString(R.string.car_action_offline) })
        assertBundlerRoundTrip(msg)
    }

    @Test
    fun `trail detail screen renders PaneTemplate and dispatches ACTION_NAVIGATE`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val trail = sampleTrail("way/77", "Captain Ahab", TrailDifficulty.EXPERT)
        val screen = CarTrailDetailScreen(testCarContext, trail, MeasurementUnit.IMPERIAL)

        val template = screen.onGetTemplate()
        assertTrue(template is PaneTemplate)
        val paneTemplate = template as PaneTemplate
        assertEquals("Captain Ahab", paneTemplate.header?.title?.toString())
        assertBundlerRoundTrip(paneTemplate)

        val navAction = paneTemplate.pane.actions.firstOrNull {
            it.title?.toString() == context.getString(R.string.car_action_drive_to_trailhead)
        }
        assertNotNull(navAction)

        navAction?.onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        val startedIntents = testCarContext.getStartCarAppIntents()
        assertEquals(1, startedIntents.size)
        assertEquals(CarContext.ACTION_NAVIGATE, startedIntents.first().action)
        assertEquals("geo", startedIntents.first().data?.scheme)
        assertTrue(startedIntents.first().dataString.orEmpty().contains("38.5733,-109.5498"))
    }

    @Test
    fun `offline regions and recent rides screens list saved items and serialize cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val region = OfflineRegion(
            id = "region_moab",
            name = "Moab Slickrock",
            centerLat = 38.5733,
            centerLon = -109.5498,
            radiusMiles = 20.0,
            trailCount = 48,
            downloadedAtMillis = 1700000000000L,
            approxSizeBytes = 256_000L,
            hasFullGeometry = true
        )
        val ride = RecordedRide(
            id = "ride-1",
            title = "Morning Slickrock Loop",
            trailName = "Slickrock",
            startTimeMillis = 1700000000000L,
            endTimeMillis = 1700001800000L,
            durationSeconds = 1800L,
            distanceMiles = 6.4,
            avgSpeedMph = 12.8,
            maxSpeedMph = 22.4,
            elevationGainFeet = 810.0,
            routePoints = listOf(GeoPoint(38.5733, -109.5498))
        )
        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.PermissionMissing,
            regions = listOf(region),
            rides = listOf(ride),
            activeSnapshot = RideNotificationSnapshot(
                status = RideRecordingStatus.RECORDING,
                trailName = "Porcupine Rim",
                elapsedSeconds = 320L,
                distanceMiles = 1.9,
                currentSpeedMph = 14.2
            )
        )

        val offlineScreen = CarOfflineRegionsScreen(testCarContext, fakeDataSource)
        ScreenController(offlineScreen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val offlineTemplate = offlineScreen.onGetTemplate() as ListTemplate
        assertEquals(1, offlineTemplate.singleList?.items?.size)
        assertEquals("Moab Slickrock", (offlineTemplate.singleList?.items?.first() as Row).title?.toString())
        assertBundlerRoundTrip(offlineTemplate)

        val ridesScreen = CarRecentRidesScreen(testCarContext, fakeDataSource)
        ScreenController(ridesScreen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val ridesTemplate = ridesScreen.onGetTemplate() as ListTemplate
        assertEquals(2, ridesTemplate.singleList?.items?.size)
        assertTrue((ridesTemplate.singleList?.items?.get(0) as Row).title.toString().contains("Active Ride"))
        assertEquals("Morning Slickrock Loop", (ridesTemplate.singleList?.items?.get(1) as Row).title?.toString())
        assertBundlerRoundTrip(ridesTemplate)

        val rideDetailScreen = CarRideDetailScreen(testCarContext, ride, MeasurementUnit.IMPERIAL)
        assertBundlerRoundTrip(rideDetailScreen.onGetTemplate())
    }

    @Test
    fun `DefaultCarTrailDataSource loads saved offline trails immediately and keeps current location enabled when permitted`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        val regionEntity = OfflineRegionEntity(
            id = "region_bentonville",
            name = "Bentonville, AR",
            centerLat = 36.3729,
            centerLon = -94.2088,
            radiusMiles = 20.0,
            trailCount = 1,
            downloadedAtMillis = 1700000000000L,
            approxSizeBytes = 12_000L,
            hasFullGeometry = true
        )
        val trailEntity = CachedTrailEntity(
            regionId = "region_bentonville",
            osmKey = "way/9001",
            osmType = "way",
            osmId = 9001L,
            name = "Slaughter Pen",
            difficultyName = TrailDifficulty.INTERMEDIATE.name,
            rawDifficultyTag = "mtb:scale=1",
            surface = "Dirt",
            centerLat = 36.3812,
            centerLon = -94.2104,
            lengthMiles = 3.4,
            operatorName = null,
            networkName = "Slaughter Pen Trails",
            description = null,
            oneway = null,
            uphillScale = null,
            isDesignatedMtb = true,
            geometryEncoded = "",
            elevationGainFeet = 320,
            elevationProfileEncoded = ""
        )
        SingletrackDatabase.getInstance(app).offlineTrailDao().replaceRegionWithTrails(
            regionEntity,
            listOf(trailEntity)
        )

        val prefs = AppPreferences(app)
        prefs.loadOfflineMapsByDefault = true
        prefs.defaultOfflineRegionId = regionEntity.id

        val dataSource = DefaultCarTrailDataSource(app)
        val nearbyFeed = dataSource.loadNearbyTrails(forceRefresh = false)
        assertTrue("Expected Loaded offline feed, got $nearbyFeed", nearbyFeed is CarTrailFeed.Loaded)
        val loaded = nearbyFeed as CarTrailFeed.Loaded
        assertTrue(loaded.isFromOfflineCache)
        assertTrue(loaded.hasLiveLocation)
        assertEquals(1, loaded.trails.size)
        assertEquals("Slaughter Pen", loaded.trails.first().name)

        val testCarContext = TestCarContext.createCarContext(app)
        val regionTrailsScreen = CarOfflineRegionTrailsScreen(
            testCarContext,
            OfflineRegion(
                id = regionEntity.id,
                name = regionEntity.name,
                centerLat = regionEntity.centerLat,
                centerLon = regionEntity.centerLon,
                radiusMiles = regionEntity.radiusMiles,
                trailCount = regionEntity.trailCount,
                downloadedAtMillis = regionEntity.downloadedAtMillis,
                approxSizeBytes = regionEntity.approxSizeBytes,
                hasFullGeometry = regionEntity.hasFullGeometry
            ),
            dataSource
        )
        ScreenController(regionTrailsScreen).moveToState(Lifecycle.State.RESUMED)
        val mapTemplate = waitForLoadedMapTemplate(regionTrailsScreen)
        assertFalse(mapTemplate.isLoading)
        assertTrue(mapTemplate.isCurrentLocationEnabled)
        assertEquals(1, mapTemplate.itemList?.items?.size)
        assertBundlerRoundTrip(mapTemplate)
    }

    @Test
    fun `LocationProvider resolves LocationManager fallback fix when FusedLocationProviderClient has no fix`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gpsFix = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 38.5733
            longitude = -109.5498
            accuracy = 12f
            time = System.currentTimeMillis()
        }
        Shadows.shadowOf(locationManager).simulateLocation(gpsFix)

        val result = LocationProvider(app).getBestLastKnownLocation(resolveLabel = false, fusedTimeoutMs = 50L)
        assertTrue("Expected Success from LocationManager fallback, got $result", result is DeviceLocationResult.Success)
        val success = result as DeviceLocationResult.Success
        assertEquals(38.5733, success.lat, 0.0001)
        assertEquals(-109.5498, success.lon, 0.0001)
    }

    @Test
    fun `CarOfflineRegionTrailsScreen recovers with retry MessageTemplate instead of infinite spinner on load error`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val failingDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.Error("DB read failed"),
            offlineRegionFeed = CarTrailFeed.Error("Offline region read failed")
        )
        val region = OfflineRegion(
            id = "region_fail",
            name = "Broken Region",
            centerLat = 38.5,
            centerLon = -109.5,
            radiusMiles = 20.0,
            trailCount = 0,
            downloadedAtMillis = 1700000000000L,
            approxSizeBytes = 1024L,
            hasFullGeometry = false
        )
        val screen = CarOfflineRegionTrailsScreen(testCarContext, region, failingDataSource)
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val template = screen.onGetTemplate()
        assertTrue("Expected MessageTemplate on offline error, got ${template::class.simpleName}", template is MessageTemplate)
        val msg = template as MessageTemplate
        assertTrue(msg.actions.any { it.title?.toString() == context.getString(R.string.car_action_retry) })
        assertBundlerRoundTrip(msg)
    }

    @Test
    fun `blank names and NaN distances do not crash MapWithContentTemplate or Bundler`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val badTrail = sampleTrail("way/bad", "   ", TrailDifficulty.UNRATED).copy(
            distanceFromUserMiles = Double.NaN,
            lengthMiles = Double.NaN
        )
        val screen = CarNearbyTrailsScreen(
            testCarContext,
            FakeCarTrailDataSource(
                nearbyFeed = CarTrailFeed.Loaded(
                    originLabel = "   ",
                    originLat = 38.5733,
                    originLon = -109.5498,
                    trails = listOf(badTrail),
                    isFromOfflineCache = true,
                    hasLiveLocation = false
                ),
                locationPermissionGranted = true
            )
        )
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val template = screen.onGetTemplate() as MapWithContentTemplate
        val contentList = template.contentTemplate as ListTemplate
        assertEquals("MTB Trail", (contentList.singleList?.items?.first() as Row).title?.toString())
        assertBundlerRoundTrip(template)
    }

    @Test
    fun `main car screen filters trails by difficulty via CarDifficultyFilterScreen and resets cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val easyTrail = sampleTrail("way/10", "Rusty Pedal", TrailDifficulty.EASY)
        val blueTrail = sampleTrail("way/20", "Klonzo Loop", TrailDifficulty.INTERMEDIATE)
        val blackTrail = sampleTrail("way/30", "Amasa Back", TrailDifficulty.ADVANCED)

        val screen = CarNearbyTrailsScreen(
            testCarContext,
            FakeCarTrailDataSource(
                nearbyFeed = CarTrailFeed.Loaded(
                    originLabel = "Moab, UT",
                    originLat = 38.5733,
                    originLon = -109.5498,
                    trails = listOf(easyTrail, blueTrail, blackTrail),
                    isFromOfflineCache = false,
                    hasLiveLocation = true
                ),
                locationPermissionGranted = true
            )
        )
        val screenManager = testCarContext.getCarService(ScreenManager::class.java)
        screenManager.push(screen)
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val initialTemplate = screen.onGetTemplate() as MapWithContentTemplate
        val initialList = initialTemplate.contentTemplate as ListTemplate
        assertEquals("Moab, UT", initialList.header?.title?.toString())
        assertEquals(3, initialList.singleList?.items?.size)

        val filterAction = initialTemplate.actionStrip?.actions?.firstOrNull {
            it.title?.toString() == context.getString(R.string.car_action_difficulty)
        }
        assertNotNull("Expected Difficulty filter action on main screen ActionStrip", filterAction)
        assertBundlerRoundTrip(initialTemplate)

        filterAction?.onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val pushedScreen = screenManager.top
        assertTrue(
            "Expected CarDifficultyFilterScreen, got ${pushedScreen::class.simpleName}",
            pushedScreen is com.example.car.CarDifficultyFilterScreen
        )
        ScreenController(pushedScreen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val filterTemplate = pushedScreen.onGetTemplate() as ListTemplate
        assertBundlerRoundTrip(filterTemplate)

        val rows = filterTemplate.singleList?.items.orEmpty().map { it as Row }
        val intermediateRow = rows.firstOrNull { it.title?.toString()?.contains("Intermediate") == true }
        assertNotNull("Expected Intermediate difficulty option", intermediateRow)
        assertEquals("1 trail", intermediateRow?.texts?.firstOrNull()?.toString())

        intermediateRow?.onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(screenManager.top is CarNearbyTrailsScreen)
        val filteredTemplate = screen.onGetTemplate() as MapWithContentTemplate
        val filteredList = filteredTemplate.contentTemplate as ListTemplate
        assertEquals("Moab, UT • Intermediate", filteredList.header?.title?.toString())
        assertEquals(1, filteredList.singleList?.items?.size)
        assertEquals("Klonzo Loop", (filteredList.singleList?.items?.first() as Row).title?.toString())
        assertEquals("way/20", screen.currentSelectedTrailKey())
        assertTrue(
            filteredTemplate.actionStrip?.actions?.any {
                it.title?.toString() == "Intermediate"
            } == true
        )
        assertBundlerRoundTrip(filteredTemplate)

        // Filtering to Expert (0 trails) shows empty-filter guidance
        screen.setDifficultyFilter(TrailDifficulty.EXPERT)
        val emptyFilteredTemplate = screen.onGetTemplate() as MapWithContentTemplate
        val emptyFilteredList = emptyFilteredTemplate.contentTemplate as ListTemplate
        assertEquals("Moab, UT • Expert", emptyFilteredList.header?.title?.toString())
        assertEquals(0, emptyFilteredList.singleList?.items?.size)
        assertEquals(
            context.getString(R.string.car_empty_filtered_trails, "Expert"),
            emptyFilteredList.singleList?.noItemsMessage?.toString()
        )
        assertBundlerRoundTrip(emptyFilteredTemplate)

        // Resetting back to All Difficulties restores all 3 trails
        screen.setDifficultyFilter(null)
        val resetTemplate = screen.onGetTemplate() as MapWithContentTemplate
        val resetList = resetTemplate.contentTemplate as ListTemplate
        assertEquals("Moab, UT", resetList.header?.title?.toString())
        assertEquals(3, resetList.singleList?.items?.size)
    }

    @Test
    fun `selecting trail centers its outline to the right of left trail list and second tap opens detail`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val firstTrail = sampleTrailWithGeometry(
            key = "way/100",
            name = "Slickrock Practice",
            difficulty = TrailDifficulty.EASY,
            points = listOf(
                GeoPoint(38.5720, -109.5200),
                GeoPoint(38.5780, -109.5120)
            )
        )
        val secondTrail = sampleTrailWithGeometry(
            key = "way/200",
            name = "Porcupine Rim",
            difficulty = TrailDifficulty.ADVANCED,
            points = listOf(
                GeoPoint(38.6100, -109.4400),
                GeoPoint(38.6300, -109.4100)
            )
        )

        val renderer = CarTrailMapSurfaceRenderer(context = context, isDarkMode = false)
        // Host landscape surface (1280x720) with left list panel occupying x = 0..500
        val surfaceWidth = 1280
        val surfaceHeight = 720
        val rightVisibleArea = Rect(520, 72, 1256, 688)
        renderer.onSurfaceAvailable(SurfaceContainer(null, surfaceWidth, surfaceHeight, 160))
        renderer.onVisibleAreaChanged(rightVisibleArea)

        val screen = CarNearbyTrailsScreen(
            testCarContext,
            FakeCarTrailDataSource(
                nearbyFeed = CarTrailFeed.Loaded(
                    originLabel = "Moab, UT",
                    originLat = 38.5733,
                    originLon = -109.5498,
                    trails = listOf(firstTrail, secondTrail),
                    isFromOfflineCache = false,
                    hasLiveLocation = true
                ),
                locationPermissionGranted = true
            ),
            mapSurfaceRenderer = renderer
        )
        val screenManager = testCarContext.getCarService(ScreenManager::class.java)
        screenManager.push(screen)
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // Initially trail #1 is selected and centered in rightVisibleArea (centerX = 888, centerY = 380)
        assertEquals("way/100", screen.currentSelectedTrailKey())
        val cam1 = renderer.currentCameraState()
        assertEquals(38.5750, cam1.centerLat, 0.001)
        assertEquals(-109.5160, cam1.centerLon, 0.001)

        val template1 = screen.onGetTemplate() as MapWithContentTemplate
        val rows1 = (template1.contentTemplate as ListTemplate).singleList?.items.orEmpty().map { it as Row }
        assertEquals(2, rows1.size)

        // Tap unselected trail #2 -> selects & centers trail #2 without pushing detail yet
        rows1[1].onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(screenManager.top is CarNearbyTrailsScreen)
        assertEquals("way/200", screen.currentSelectedTrailKey())

        val cam2 = renderer.currentCameraState()
        assertEquals(38.6200, cam2.centerLat, 0.002)
        assertEquals(-109.4250, cam2.centerLon, 0.002)

        // Verify projected midpoint of selected trail #2 maps right to rightVisibleArea's center
        val viewport = renderer.currentRightViewport(surfaceWidth, surfaceHeight)
        assertEquals(rightVisibleArea, viewport)
        val baseTilePx = 256f
        val z = cam2.zoom.toDouble()
        val cTileX = WebMercatorUtils.lonToTileX(cam2.centerLon, z)
        val cTileY = WebMercatorUtils.latToTileY(cam2.centerLat, z)
        val projectedStartX = CarTrailMapSurfaceRenderer.projectLon(
            secondTrail.routeSegments.first()[0].lon,
            z,
            cTileX,
            viewport.exactCenterX(),
            baseTilePx
        )
        val projectedEndX = CarTrailMapSurfaceRenderer.projectLon(
            secondTrail.routeSegments.first()[1].lon,
            z,
            cTileX,
            viewport.exactCenterX(),
            baseTilePx
        )
        val projectedStartY = CarTrailMapSurfaceRenderer.projectLat(
            secondTrail.routeSegments.first()[0].lat,
            z,
            cTileY,
            viewport.exactCenterY(),
            baseTilePx
        )
        val projectedEndY = CarTrailMapSurfaceRenderer.projectLat(
            secondTrail.routeSegments.first()[1].lat,
            z,
            cTileY,
            viewport.exactCenterY(),
            baseTilePx
        )
        val projectedCenterX = (projectedStartX + projectedEndX) / 2f
        val projectedCenterY = (projectedStartY + projectedEndY) / 2f
        assertEquals(rightVisibleArea.exactCenterX(), projectedCenterX, 1.5f)
        assertEquals(rightVisibleArea.exactCenterY(), projectedCenterY, 1.5f)
        assertTrue("Selected trail must render right of left list panel", projectedStartX > rightVisibleArea.left)

        // Render frame to a bitmap Canvas and verify ShadowCanvas drew trail outline paths & label text
        val bmp = Bitmap.createBitmap(surfaceWidth, surfaceHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        renderer.drawFrame(canvas, surfaceWidth, surfaceHeight, 160)
        val shadowCanvas = Shadows.shadowOf(canvas)
        assertTrue("Expected trail outline paths drawn on surface canvas", shadowCanvas.pathPaintHistoryCount >= 3)
        assertTrue("Expected selected trail name drawn on surface canvas", shadowCanvas.textHistoryCount >= 1)
        bmp.recycle()

        // Verify direct hit-testing on map selects a trail outline
        val hit = renderer.findHitTrail(
            x = projectedCenterX,
            y = projectedCenterY,
            viewport = viewport,
            baseTilePx = baseTilePx,
            hitThresholdPx = 28f
        )
        assertEquals("way/200", hit?.osmKey)

        // Tap selected trail #2 again -> pushes CarTrailDetailScreen
        val template2 = screen.onGetTemplate() as MapWithContentTemplate
        val rows2 = (template2.contentTemplate as ListTemplate).singleList?.items.orEmpty().map { it as Row }
        rows2[1].onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(screenManager.top is CarTrailDetailScreen)
        renderer.release()
    }

    @Test
    fun `right viewport fallback reserves left trail list area when host has not inset visibleArea`() {
        val reserved = CarTrailMapSurfaceRenderer.computeRightSideViewport(
            surfaceWidth = 1280,
            surfaceHeight = 720,
            visibleArea = Rect(0, 0, 1280, 720),
            stableArea = null
        )
        assertTrue("Fallback right viewport must start right of left list", reserved.left >= 500)
        assertTrue("Fallback right viewport center must sit in right region", reserved.exactCenterX() > 750f)
    }

    private fun waitForLoadedMapTemplate(screen: CarOfflineRegionTrailsScreen): PlaceListMapTemplate {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val tpl = screen.onGetTemplate()
            if (tpl is PlaceListMapTemplate && !tpl.isLoading) {
                return tpl
            }
            Thread.sleep(20L)
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        return screen.onGetTemplate() as PlaceListMapTemplate
    }

    private fun assertBundlerRoundTrip(template: Template) {
        clearRobolectricCharacterStyleData(template)
        val wrapper = TemplateWrapper.wrap(template)
        val bundle = Bundler.toBundle(wrapper)
        val restored = Bundler.fromBundle(bundle)
        assertTrue(restored is TemplateWrapper)
    }

    private fun clearRobolectricCharacterStyleData(template: Template) {
        val roboField = runCatching {
            android.text.style.CharacterStyle::class.java.getDeclaredField("__robo_data__").apply {
                isAccessible = true
            }
        }.getOrNull() ?: return

        val items = when (template) {
            is PlaceListMapTemplate -> template.itemList?.items.orEmpty()
            is ListTemplate -> template.singleList?.items.orEmpty()
            is MapWithContentTemplate -> (template.contentTemplate as? ListTemplate)?.singleList?.items.orEmpty()
            else -> emptyList()
        }
        for (item in items) {
            val row = item as? Row ?: continue
            for (carText in row.texts) {
                for (spanWrapper in carText.spans) {
                    runCatching { roboField.set(spanWrapper.carSpan, null) }
                }
            }
        }
    }

    private fun sampleTrailWithGeometry(
        key: String,
        name: String,
        difficulty: TrailDifficulty,
        points: List<GeoPoint>
    ): Trail = sampleTrail(key, name, difficulty).copy(
        centerLat = points.map { it.lat }.average(),
        centerLon = points.map { it.lon }.average(),
        geometry = points,
        routeSegments = listOf(points)
    )

    private fun sampleTrail(
        key: String,
        name: String,
        difficulty: TrailDifficulty
    ): Trail = Trail(
        osmKey = key,
        osmType = "way",
        osmId = 101L,
        name = name,
        difficulty = difficulty,
        rawDifficultyTag = "mtb:scale=3",
        surface = "Slickrock",
        centerLat = 38.5733,
        centerLon = -109.5498,
        distanceFromUserMiles = 2.4,
        bearingDegrees = 45.0,
        bearingCardinal = "NE",
        lengthMiles = 4.2,
        operatorName = "BLM",
        networkName = "Amasa Back Trails",
        description = null,
        oneway = null,
        uphillScale = null,
        isDesignatedMtb = true,
        isOfflineCached = true,
        elevationGainFeet = 640
    )

    private class FakeCarTrailDataSource(
        private val nearbyFeed: CarTrailFeed,
        private val offlineRegionFeed: CarTrailFeed = nearbyFeed,
        private val regions: List<OfflineRegion> = emptyList(),
        private val rides: List<RecordedRide> = emptyList(),
        private val activeSnapshot: RideNotificationSnapshot? = null,
        private val locationPermissionGranted: Boolean = true
    ) : CarTrailDataSource {
        override suspend fun loadNearbyTrails(forceRefresh: Boolean): CarTrailFeed = nearbyFeed
        override suspend fun loadOfflineRegions(): List<OfflineRegion> = regions
        override suspend fun loadOfflineRegionTrails(region: OfflineRegion): CarTrailFeed = offlineRegionFeed
        override suspend fun loadRecentRides(): List<RecordedRide> = rides
        override fun currentMeasurementUnit(): MeasurementUnit = MeasurementUnit.IMPERIAL
        override fun activeRideSnapshot(): RideNotificationSnapshot? = activeSnapshot
        override fun hasLocationPermission(): Boolean = locationPermissionGranted
    }
}
