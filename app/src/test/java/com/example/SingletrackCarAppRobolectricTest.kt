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
        val testCarContext = createTestCarContext(context, apiLevel = 7)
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
        val allowAction = msg.actions.firstOrNull { it.title?.toString() == context.getString(R.string.car_action_grant_location) }
        val offlineAction = msg.actions.firstOrNull { it.title?.toString() == context.getString(R.string.car_action_offline) }
        assertNotNull(allowAction)
        assertNotNull(offlineAction)
        assertTrue(
            "Allow Location triggers phone permission dialog and must use ParkedOnlyOnClickListener",
            allowAction!!.onClickDelegate?.isParkedOnly == true
        )
        assertFalse(
            "Offline Regions browser must remain usable while driving",
            offlineAction!!.onClickDelegate?.isParkedOnly == true
        )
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

        val testCarContext = createTestCarContext(app, apiLevel = 7)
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
        val contentList = mapTemplate.contentTemplate as ListTemplate
        assertFalse(contentList.isLoading)
        assertNotNull(mapTemplate.mapController)
        assertNotNull(mapTemplate.actionStrip)
        assertEquals("Bentonville, AR", contentList.header?.title?.toString())
        assertEquals(androidx.car.app.model.Action.BACK, contentList.header?.startHeaderAction)
        assertEquals(1, contentList.singleList?.items?.size)
        assertBundlerRoundTrip(mapTemplate)
    }

    @Test
    fun `offline region map renders trail outlines, supports selection, detail tap, filtering, and API 6 fallback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trail1 = sampleTrailWithGeometry(
            key = "way/off1",
            name = "Handcut Hollow",
            difficulty = TrailDifficulty.EASY,
            points = listOf(GeoPoint(36.3700, -94.2100), GeoPoint(36.3760, -94.2020))
        )
        val trail2 = sampleTrailWithGeometry(
            key = "way/off2",
            name = "Coler Fire Line",
            difficulty = TrailDifficulty.ADVANCED,
            points = listOf(GeoPoint(36.3600, -94.2300), GeoPoint(36.3680, -94.2200))
        )
        val region = OfflineRegion(
            id = "region_coler",
            name = "Coler MTB Preserve",
            centerLat = 36.3680,
            centerLon = -94.2150,
            radiusMiles = 10.0,
            trailCount = 2,
            downloadedAtMillis = 1700000000000L,
            approxSizeBytes = 24_000L,
            hasFullGeometry = true
        )
        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.PermissionMissing,
            offlineRegionFeed = CarTrailFeed.Loaded(
                originLabel = region.name,
                originLat = region.centerLat,
                originLon = region.centerLon,
                trails = listOf(trail1, trail2),
                isFromOfflineCache = true,
                hasLiveLocation = false
            )
        )

        val api7Context = createTestCarContext(context, apiLevel = 7)
        val renderer = CarTrailMapSurfaceRenderer(context = context, isDarkMode = false)
        renderer.onSurfaceAvailable(SurfaceContainer(null, 1280, 720, 160))
        renderer.onVisibleAreaChanged(Rect(520, 72, 1256, 688))

        val screen = CarOfflineRegionTrailsScreen(api7Context, region, fakeDataSource, renderer)
        val screenManager = api7Context.getCarService(ScreenManager::class.java)
        screenManager.push(screen)
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val initialTemplate = screen.onGetTemplate() as MapWithContentTemplate
        val actions = initialTemplate.actionStrip?.actions.orEmpty()
        assertEquals(2, actions.size)
        assertTrue(actions.all { it.icon != null })
        assertTrue(actions.count { !it.title?.toString().isNullOrBlank() } <= 1)
        assertEquals("way/off1", screen.currentSelectedTrailKey())

        val bmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        renderer.drawFrame(canvas, 1280, 720, 160)
        assertTrue(Shadows.shadowOf(canvas).pathPaintHistoryCount >= 3)
        assertTrue(Shadows.shadowOf(canvas).textHistoryCount >= 1)
        bmp.recycle()

        val rows1 = (initialTemplate.contentTemplate as ListTemplate).singleList?.items.orEmpty().map { it as Row }
        rows1[1].onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("way/off2", screen.currentSelectedTrailKey())
        assertTrue(screenManager.top is CarOfflineRegionTrailsScreen)

        val rows2 = ((screen.onGetTemplate() as MapWithContentTemplate).contentTemplate as ListTemplate)
            .singleList?.items.orEmpty().map { it as Row }
        rows2[1].onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(screenManager.top is CarTrailDetailScreen)
        renderer.release()

        screen.setDifficultyFilter(TrailDifficulty.EASY)
        val filteredList = ((screen.onGetTemplate() as MapWithContentTemplate).contentTemplate as ListTemplate)
        assertEquals("Coler MTB Preserve • Easy", filteredList.header?.title?.toString())
        assertEquals(1, filteredList.singleList?.items?.size)

        // Pre-API 7 hosts still fall back cleanly to PlaceListMapTemplate.
        val api6Context = createTestCarContext(context, apiLevel = 6)
        val legacyScreen = CarOfflineRegionTrailsScreen(api6Context, region, fakeDataSource)
        ScreenController(legacyScreen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(legacyScreen.onGetTemplate() is PlaceListMapTemplate)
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
        val testCarContext = createTestCarContext(context, apiLevel = 7)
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
        val testCarContext = createTestCarContext(context, apiLevel = 7)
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
        val testCarContext = createTestCarContext(context, apiLevel = 7)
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

    @Test
    fun `main action strip has icons on all actions and at most one label button`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = createTestCarContext(context, apiLevel = 7)
        val screen = CarNearbyTrailsScreen(
            testCarContext,
            FakeCarTrailDataSource(
                nearbyFeed = CarTrailFeed.Loaded(
                    originLabel = "Moab, UT",
                    originLat = 38.5733,
                    originLon = -109.5498,
                    trails = listOf(sampleTrail("way/1", "Amasa Back", TrailDifficulty.ADVANCED)),
                    isFromOfflineCache = false,
                    hasLiveLocation = true
                ),
                locationPermissionGranted = true
            )
        )
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val template = screen.onGetTemplate() as MapWithContentTemplate
        val actions = template.actionStrip?.actions.orEmpty()
        assertEquals(3, actions.size)
        assertTrue("Every ActionStrip button should provide an icon", actions.all { it.icon != null })
        val titledCount = actions.count { !it.title?.toString().isNullOrBlank() }
        assertTrue("Car App design guidelines permit at most 1 label button in ActionStrip (found $titledCount)", titledCount <= 1)
        assertBundlerRoundTrip(template)
    }

    @Test
    fun `hosts below car app API 7 or before handshake fall back to PlaceListMapTemplate cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (apiLevel in listOf(0, 6)) {
            val testCarContext = if (apiLevel == 0) {
                TestCarContext.createCarContext(context)
            } else {
                createTestCarContext(context, apiLevel = apiLevel)
            }
            val screen = CarNearbyTrailsScreen(
                testCarContext,
                FakeCarTrailDataSource(
                    nearbyFeed = CarTrailFeed.Loaded(
                        originLabel = "Moab, UT",
                        originLat = 38.5733,
                        originLon = -109.5498,
                        trails = listOf(sampleTrail("way/1", "Slickrock", TrailDifficulty.INTERMEDIATE)),
                        isFromOfflineCache = false,
                        hasLiveLocation = true
                    ),
                    locationPermissionGranted = true
                )
            )
            ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            val template = screen.onGetTemplate()
            assertTrue(
                "Expected PlaceListMapTemplate on API $apiLevel host, got ${template::class.simpleName}",
                template is PlaceListMapTemplate
            )
            val mapTemplate = template as PlaceListMapTemplate
            assertEquals(1, mapTemplate.itemList?.items?.size)
            assertEquals(null, screen.activeMapRenderer())
            assertBundlerRoundTrip(mapTemplate)
        }
    }

    private fun createTestCarContext(context: Context, apiLevel: Int): TestCarContext {
        val testCarContext = TestCarContext.createCarContext(context)
        val apiField = generateSequence(testCarContext::class.java as Class<*>?) { it.superclass }
            .firstNotNullOfOrNull { cls ->
                runCatching { cls.getDeclaredField("mCarAppApiLevel").apply { isAccessible = true } }.getOrNull()
            }
        assertNotNull("Expected mCarAppApiLevel field on CarContext", apiField)
        apiField?.setInt(testCarContext, apiLevel)
        return testCarContext
    }

    @Test
    fun `surface renderer safely handles very long trail names without crashing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val longName = "Very Long Mountain Bike Singletrack Loop Name That Exceeds A Narrow Car Viewport By Far"
        val trail = sampleTrailWithGeometry(
            key = "way/long",
            name = longName,
            difficulty = TrailDifficulty.EXPERT,
            points = listOf(GeoPoint(38.5720, -109.5200), GeoPoint(38.5780, -109.5120))
        )
        val renderer = CarTrailMapSurfaceRenderer(context = context, isDarkMode = true)
        renderer.onSurfaceAvailable(SurfaceContainer(null, 800, 480, 160))
        renderer.onVisibleAreaChanged(Rect(360, 48, 784, 464))
        renderer.updateMapState(
            trails = listOf(trail),
            selectedTrailKey = trail.osmKey,
            originLat = 38.5733,
            originLon = -109.5498,
            hasLiveLocation = true,
            recenterCamera = true
        )
        val bmp = Bitmap.createBitmap(800, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        renderer.drawFrame(canvas, 800, 480, 160)
        assertTrue(Shadows.shadowOf(canvas).textHistoryCount >= 1)
        bmp.recycle()
        renderer.release()
    }

    @Test
    fun `switching between current location map and offline map reuses one session surface renderer and preserves scrolling`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = createTestCarContext(context, apiLevel = 7)
        val nearbyTrail = sampleTrailWithGeometry(
            key = "way/nearby",
            name = "Amasa Back",
            difficulty = TrailDifficulty.ADVANCED,
            points = listOf(GeoPoint(38.5450, -109.5900), GeoPoint(38.5550, -109.5800))
        )
        val offlineTrail = sampleTrailWithGeometry(
            key = "way/offline",
            name = "Slaughter Pen",
            difficulty = TrailDifficulty.INTERMEDIATE,
            points = listOf(GeoPoint(36.3700, -94.2100), GeoPoint(36.3800, -94.2000))
        )
        val region = OfflineRegion(
            id = "region_bentonville",
            name = "Bentonville",
            centerLat = 36.3750,
            centerLon = -94.2050,
            radiusMiles = 15.0,
            trailCount = 1,
            downloadedAtMillis = 1700000000000L,
            approxSizeBytes = 16_000L,
            hasFullGeometry = true
        )
        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.Loaded(
                originLabel = "Moab, UT",
                originLat = 38.5733,
                originLon = -109.5498,
                trails = listOf(nearbyTrail),
                isFromOfflineCache = false,
                hasLiveLocation = true
            ),
            offlineRegionFeed = CarTrailFeed.Loaded(
                originLabel = "Bentonville",
                originLat = region.centerLat,
                originLon = region.centerLon,
                trails = listOf(offlineTrail),
                isFromOfflineCache = true,
                hasLiveLocation = false
            )
        )

        val session = SingletrackCarSession { fakeDataSource }
        val sessionController = SessionController(session, testCarContext, Intent())
        sessionController.moveToState(Lifecycle.State.RESUMED)
        val nearbyScreen = testCarContext.getCarService(ScreenManager::class.java).top as CarNearbyTrailsScreen
        val nearbyController = ScreenController(nearbyScreen)
        nearbyController.moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val sharedRenderer = nearbyScreen.activeMapRenderer()
        assertNotNull(sharedRenderer)
        sharedRenderer!!.onSurfaceAvailable(SurfaceContainer(null, 1280, 720, 160))
        sharedRenderer.onVisibleAreaChanged(Rect(520, 72, 1256, 688))
        assertEquals(38.5500, sharedRenderer.currentCameraState().centerLat, 0.002)

        // Open downloaded offline map screen (without injecting a renderer).
        val offlineScreen = CarOfflineRegionTrailsScreen(testCarContext, region, fakeDataSource)
        val offlineController = ScreenController(offlineScreen)
        offlineController.moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(
            "Expected offline map screen to reuse the session renderer instead of replacing SurfaceCallback",
            offlineScreen.activeMapRenderer() === sharedRenderer
        )
        assertEquals(36.3750, sharedRenderer.currentCameraState().centerLat, 0.002)

        // Scrolling on offline map must move the camera (surfaceContainer must stay attached).
        val offlineLonBefore = sharedRenderer.currentCameraState().centerLon
        sharedRenderer.onScroll(120f, 0f)
        assertTrue(sharedRenderer.currentCameraState().centerLon > offlineLonBefore)

        // Non-finite gestures must be ignored cleanly.
        val stableBeforeBadGesture = sharedRenderer.currentCameraState()
        sharedRenderer.onScroll(Float.NaN, 10f)
        sharedRenderer.onFling(Float.POSITIVE_INFINITY, 0f)
        assertEquals(stableBeforeBadGesture, sharedRenderer.currentCameraState())

        // Pop offline map and resume nearby map -> same renderer, nearby camera restored, scroll still works.
        offlineController.moveToState(Lifecycle.State.DESTROYED)
        nearbyController.moveToState(Lifecycle.State.STARTED)
        nearbyController.moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(nearbyScreen.activeMapRenderer() === sharedRenderer)
        assertEquals(38.5500, sharedRenderer.currentCameraState().centerLat, 0.002)
        val nearbyLonBefore = sharedRenderer.currentCameraState().centerLon
        sharedRenderer.onScroll(-120f, 0f)
        assertTrue(sharedRenderer.currentCameraState().centerLon < nearbyLonBefore)

        sessionController.moveToState(Lifecycle.State.DESTROYED)
    }

    @Test
    fun `recenter button centers on user location while trail tap centers on trail and hydration preserves camera`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = createTestCarContext(context, apiLevel = 7)
        val trail1 = sampleTrail("way/t1", "West Trail", TrailDifficulty.EASY).copy(
            centerLat = 38.5800,
            centerLon = -109.6100
        )
        val trail2 = sampleTrailWithGeometry(
            key = "way/t2",
            name = "East Trail",
            difficulty = TrailDifficulty.ADVANCED,
            points = listOf(GeoPoint(38.6200, -109.4200), GeoPoint(38.6400, -109.4000))
        )
        val hydratedPoints = listOf(GeoPoint(38.5750, -109.6150), GeoPoint(38.5850, -109.6050))
        val userLat = 38.5200
        val userLon = -109.5400

        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.Loaded(
                originLabel = "Region Center",
                originLat = 38.5700,
                originLon = -109.5500,
                trails = listOf(trail1, trail2),
                isFromOfflineCache = true,
                hasLiveLocation = true,
                userLat = userLat,
                userLon = userLon
            ),
            locationPermissionGranted = true,
            trailGeometryOverride = mapOf("way/t1" to hydratedPoints)
        )
        val renderer = CarTrailMapSurfaceRenderer(context = context, isDarkMode = false)
        renderer.onSurfaceAvailable(SurfaceContainer(null, 1280, 720, 160))
        renderer.onVisibleAreaChanged(Rect(520, 72, 1256, 688))

        val screen = CarNearbyTrailsScreen(testCarContext, fakeDataSource, renderer)
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val mapTemplate = screen.onGetTemplate() as MapWithContentTemplate
        val recenterAction = mapTemplate.mapController?.mapActionStrip?.actions?.get(1)
        assertNotNull(recenterAction)
        recenterAction!!.onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val afterRecenter = renderer.currentCameraState()
        assertEquals(userLat, afterRecenter.centerLat, 0.001)
        assertEquals(userLon, afterRecenter.centerLon, 0.001)

        // Geometry hydration completing after user recentered must not hijack camera back to trail.
        Thread.sleep(50L)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val afterHydration = renderer.currentCameraState()
        assertEquals(userLat, afterHydration.centerLat, 0.001)
        assertEquals(userLon, afterHydration.centerLon, 0.001)

        // Tapping trail #2 row centers on trail #2.
        val rows = (mapTemplate.contentTemplate as ListTemplate).singleList?.items.orEmpty().map { it as Row }
        rows[1].onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(38.6300, renderer.currentCameraState().centerLat, 0.002)
        assertEquals(-109.4100, renderer.currentCameraState().centerLon, 0.002)

        // Phone trail focus helper matches bounding box / single-point zoom semantics.
        val singleFocus = com.example.ui.components.computeTrailFocusCamera(trail1)
        assertEquals(trail1.centerLat, singleFocus.centerLat, 0.0001)
        assertEquals(trail1.centerLon, singleFocus.centerLon, 0.0001)
        val segmentFocus = com.example.ui.components.computeTrailFocusCamera(trail2)
        assertEquals(38.6300, segmentFocus.centerLat, 0.002)
        assertEquals(-109.4100, segmentFocus.centerLon, 0.002)

        renderer.release()
    }

    @Test
    fun `offline region map center button fetches last known user location when missing from feed`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = createTestCarContext(context, apiLevel = 7)
        val region = OfflineRegion(
            id = "region_moab_locate",
            name = "Moab Offline",
            centerLat = 38.5733,
            centerLon = -109.5498,
            radiusMiles = 15.0,
            trailCount = 1,
            downloadedAtMillis = 1700000000000L,
            approxSizeBytes = 16_000L,
            hasFullGeometry = true
        )
        val trail = sampleTrailWithGeometry(
            key = "way/o1",
            name = "Klondike",
            difficulty = TrailDifficulty.INTERMEDIATE,
            points = listOf(GeoPoint(38.6900, -109.7100), GeoPoint(38.7000, -109.7000))
        )
        val liveUserPoint = GeoPoint(38.5111, -109.4888)
        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.PermissionMissing,
            offlineRegionFeed = CarTrailFeed.Loaded(
                originLabel = region.name,
                originLat = region.centerLat,
                originLon = region.centerLon,
                trails = listOf(trail),
                isFromOfflineCache = true,
                hasLiveLocation = false
            ),
            locationPermissionGranted = true,
            lastKnownUserLocationOverride = liveUserPoint
        )
        val renderer = CarTrailMapSurfaceRenderer(context = context, isDarkMode = false)
        renderer.onSurfaceAvailable(SurfaceContainer(null, 1280, 720, 160))
        renderer.onVisibleAreaChanged(Rect(520, 72, 1256, 688))

        val screen = CarOfflineRegionTrailsScreen(testCarContext, region, fakeDataSource, renderer)
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val mapTemplate = screen.onGetTemplate() as MapWithContentTemplate
        val recenterAction = mapTemplate.mapController?.mapActionStrip?.actions?.get(1)
        assertNotNull(recenterAction)
        recenterAction!!.onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Thread.sleep(50L)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals(liveUserPoint.lat, renderer.currentCameraState().centerLat, 0.001)
        assertEquals(liveUserPoint.lon, renderer.currentCameraState().centerLon, 0.001)
        renderer.release()
    }

    @Test
    fun `updateMapState preserves explicit user location until clearUserLocation is true`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val renderer = CarTrailMapSurfaceRenderer(context = context, isDarkMode = false)
        val trail = sampleTrailWithGeometry(
            key = "way/p1",
            name = "Whole Enchilada",
            difficulty = TrailDifficulty.ADVANCED,
            points = listOf(GeoPoint(38.6000, -109.5000), GeoPoint(38.6200, -109.4800))
        )

        renderer.updateMapState(
            trails = listOf(trail),
            selectedTrailKey = trail.osmKey,
            originLat = 38.5733,
            originLon = -109.5498,
            hasLiveLocation = true,
            recenterCamera = false,
            userLat = null,
            userLon = null
        )
        assertFalse(renderer.hasExplicitUserLocation())

        renderer.updateMapState(
            trails = listOf(trail),
            selectedTrailKey = trail.osmKey,
            originLat = 38.5733,
            originLon = -109.5498,
            hasLiveLocation = true,
            recenterCamera = false,
            userLat = 38.5200,
            userLon = -109.5800
        )
        assertTrue(renderer.hasExplicitUserLocation())

        // Subsequent update with null user coords (e.g. geometry hydration) must preserve resolved dot.
        renderer.updateMapState(
            trails = listOf(trail),
            selectedTrailKey = trail.osmKey,
            originLat = 38.5733,
            originLon = -109.5498,
            hasLiveLocation = false,
            recenterCamera = false,
            userLat = null,
            userLon = null
        )
        assertTrue(renderer.hasExplicitUserLocation())
        renderer.recenterOnUserLocation()
        assertEquals(38.5200, renderer.currentCameraState().centerLat, 0.001)
        assertEquals(-109.5800, renderer.currentCameraState().centerLon, 0.001)

        renderer.updateMapState(
            trails = listOf(trail),
            selectedTrailKey = trail.osmKey,
            originLat = 38.5733,
            originLon = -109.5498,
            hasLiveLocation = false,
            recenterCamera = false,
            userLat = null,
            userLon = null,
            clearUserLocation = true
        )
        assertFalse(renderer.hasExplicitUserLocation())
        renderer.release()
    }

    @Test
    fun `nearby offline fallback with hasLiveLocation true resolves real user location on recenter`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = createTestCarContext(context, apiLevel = 7)
        val regionCenter = GeoPoint(38.5733, -109.5498)
        val freshUserPoint = GeoPoint(38.4900, -109.4200)
        val trail = sampleTrailWithGeometry(
            key = "way/n1",
            name = "Slickrock",
            difficulty = TrailDifficulty.INTERMEDIATE,
            points = listOf(GeoPoint(38.6500, -109.6000), GeoPoint(38.6600, -109.5900))
        )
        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.Loaded(
                originLabel = "Moab Offline",
                originLat = regionCenter.lat,
                originLon = regionCenter.lon,
                trails = listOf(trail),
                isFromOfflineCache = true,
                hasLiveLocation = true,
                userLat = null,
                userLon = null
            ),
            locationPermissionGranted = true,
            lastKnownUserLocationOverride = null,
            resolveUserLocationOverride = freshUserPoint
        )
        val renderer = CarTrailMapSurfaceRenderer(context = context, isDarkMode = false)
        renderer.onSurfaceAvailable(SurfaceContainer(null, 1280, 720, 160))
        renderer.onVisibleAreaChanged(Rect(520, 72, 1256, 688))

        val screen = CarNearbyTrailsScreen(testCarContext, fakeDataSource, renderer)
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Thread.sleep(50L)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(renderer.hasExplicitUserLocation())
        val mapTemplate = screen.onGetTemplate() as MapWithContentTemplate
        val recenterAction = mapTemplate.mapController?.mapActionStrip?.actions?.get(1)
        assertNotNull(recenterAction)
        recenterAction!!.onClickDelegate?.sendClick(
            object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = Unit
                override fun onFailure(response: Bundleable) = Unit
            }
        )
        Thread.sleep(50L)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals(freshUserPoint.lat, renderer.currentCameraState().centerLat, 0.001)
        assertEquals(freshUserPoint.lon, renderer.currentCameraState().centerLon, 0.001)
        renderer.release()
    }

    @Test
    fun `offline region prefetches user location and draws user dot above trail outlines`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = createTestCarContext(context, apiLevel = 7)
        val region = OfflineRegion(
            id = "region_prefetch",
            name = "Moab Offline",
            centerLat = 38.5733,
            centerLon = -109.5498,
            radiusMiles = 15.0,
            trailCount = 1,
            downloadedAtMillis = 1700000000000L,
            approxSizeBytes = 16_000L,
            hasFullGeometry = true
        )
        val liveUserPoint = GeoPoint(38.5111, -109.4888)
        val trail = sampleTrailWithGeometry(
            key = "way/d1",
            name = "Porcupine Rim",
            difficulty = TrailDifficulty.ADVANCED,
            points = listOf(GeoPoint(38.5000, -109.5000), GeoPoint(38.5222, -109.4776))
        )
        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.PermissionMissing,
            offlineRegionFeed = CarTrailFeed.Loaded(
                originLabel = region.name,
                originLat = region.centerLat,
                originLon = region.centerLon,
                trails = listOf(trail),
                isFromOfflineCache = true,
                hasLiveLocation = false
            ),
            locationPermissionGranted = true,
            lastKnownUserLocationOverride = null,
            resolveUserLocationOverride = liveUserPoint
        )
        val renderer = CarTrailMapSurfaceRenderer(context = context, isDarkMode = false)
        renderer.onSurfaceAvailable(SurfaceContainer(null, 1280, 720, 160))
        renderer.onVisibleAreaChanged(Rect(520, 72, 1256, 688))

        val screen = CarOfflineRegionTrailsScreen(testCarContext, region, fakeDataSource, renderer)
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        Thread.sleep(60L)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(renderer.hasExplicitUserLocation())
        val bitmap = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        renderer.drawFrame(Canvas(bitmap), 1280, 720, 160)
        renderer.release()
    }

    private fun waitForLoadedMapTemplate(screen: CarOfflineRegionTrailsScreen): MapWithContentTemplate {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val tpl = screen.onGetTemplate()
            if (tpl is MapWithContentTemplate && (tpl.contentTemplate as? ListTemplate)?.isLoading == false) {
                return tpl
            }
            Thread.sleep(20L)
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        return screen.onGetTemplate() as MapWithContentTemplate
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
        private val locationPermissionGranted: Boolean = true,
        private val trailGeometryOverride: Map<String, List<GeoPoint>> = emptyMap(),
        private val lastKnownUserLocationOverride: GeoPoint? = null,
        private val resolveUserLocationOverride: GeoPoint? = lastKnownUserLocationOverride
    ) : CarTrailDataSource {
        override suspend fun loadNearbyTrails(forceRefresh: Boolean): CarTrailFeed = nearbyFeed
        override suspend fun loadOfflineRegions(): List<OfflineRegion> = regions
        override suspend fun loadOfflineRegionTrails(region: OfflineRegion): CarTrailFeed = offlineRegionFeed
        override suspend fun loadTrailGeometry(trail: Trail): List<GeoPoint> =
            trailGeometryOverride[trail.osmKey].orEmpty()
        override suspend fun getLastKnownUserLocation(): GeoPoint? = lastKnownUserLocationOverride
        override suspend fun resolveUserLocation(): GeoPoint? = resolveUserLocationOverride
        override suspend fun loadRecentRides(): List<RecordedRide> = rides
        override fun currentMeasurementUnit(): MeasurementUnit = MeasurementUnit.IMPERIAL
        override fun activeRideSnapshot(): RideNotificationSnapshot? = activeSnapshot
        override fun hasLocationPermission(): Boolean = locationPermissionGranted
    }
}
