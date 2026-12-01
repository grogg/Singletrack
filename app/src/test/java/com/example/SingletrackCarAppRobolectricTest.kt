package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.car.app.CarContext
import androidx.car.app.OnDoneCallback
import androidx.car.app.ScreenManager
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.Row
import androidx.car.app.serialization.Bundleable
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestCarContext
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.example.car.CarNearbyTrailsScreen
import com.example.car.CarOfflineRegionsScreen
import com.example.car.CarRecentRidesScreen
import com.example.car.CarTrailDataSource
import com.example.car.CarTrailDetailScreen
import com.example.car.CarTrailFeed
import com.example.car.SingletrackCarAppService
import com.example.car.SingletrackCarSession
import com.example.data.location.RideNotificationSnapshot
import com.example.domain.model.GeoPoint
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.OfflineRegion
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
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
    fun `session creates nearby trails screen and renders PlaceListMapTemplate`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.Loaded(
                originLabel = "Moab, UT",
                originLat = 38.5733,
                originLon = -109.5498,
                trails = listOf(sampleTrail("way/1", "Amasa Back", TrailDifficulty.ADVANCED)),
                isFromOfflineCache = false,
                hasLiveLocation = true
            )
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
        assertTrue("Expected PlaceListMapTemplate, got ${template::class.simpleName}", template is PlaceListMapTemplate)
        val mapTemplate = template as PlaceListMapTemplate
        assertEquals("Moab, UT", mapTemplate.title?.toString())
        assertFalse(mapTemplate.isLoading)
        assertEquals(1, mapTemplate.itemList?.items?.size)
        val row = mapTemplate.itemList?.items?.first() as Row
        assertEquals("Amasa Back", row.title?.toString())
    }

    @Test
    fun `missing location permission shows MessageTemplate when no offline trails exist`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val screen = CarNearbyTrailsScreen(
            testCarContext,
            FakeCarTrailDataSource(nearbyFeed = CarTrailFeed.PermissionMissing)
        )
        val controller = ScreenController(screen)
        controller.moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val template = screen.onGetTemplate()
        assertTrue(template is MessageTemplate)
        val msg = template as MessageTemplate
        assertTrue(msg.actions.any { it.title?.toString() == context.getString(R.string.car_action_refresh) })
        assertTrue(msg.actions.any { it.title?.toString() == context.getString(R.string.car_action_offline) })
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
    fun `offline regions and recent rides screens list saved items`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testCarContext = TestCarContext.createCarContext(context)
        val fakeDataSource = FakeCarTrailDataSource(
            nearbyFeed = CarTrailFeed.PermissionMissing,
            regions = listOf(
                OfflineRegion(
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
            ),
            rides = listOf(
                RecordedRide(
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
            ),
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

        val ridesScreen = CarRecentRidesScreen(testCarContext, fakeDataSource)
        ScreenController(ridesScreen).moveToState(Lifecycle.State.RESUMED)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val ridesTemplate = ridesScreen.onGetTemplate() as ListTemplate
        assertEquals(2, ridesTemplate.singleList?.items?.size)
        assertTrue((ridesTemplate.singleList?.items?.get(0) as Row).title.toString().contains("Active Ride"))
        assertEquals("Morning Slickrock Loop", (ridesTemplate.singleList?.items?.get(1) as Row).title?.toString())
    }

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
        private val regions: List<OfflineRegion> = emptyList(),
        private val rides: List<RecordedRide> = emptyList(),
        private val activeSnapshot: RideNotificationSnapshot? = null
    ) : CarTrailDataSource {
        override suspend fun loadNearbyTrails(forceRefresh: Boolean): CarTrailFeed = nearbyFeed
        override suspend fun loadOfflineRegions(): List<OfflineRegion> = regions
        override suspend fun loadOfflineRegionTrails(region: OfflineRegion): CarTrailFeed = nearbyFeed
        override suspend fun loadRecentRides(): List<RecordedRide> = rides
        override fun currentMeasurementUnit(): MeasurementUnit = MeasurementUnit.IMPERIAL
        override fun activeRideSnapshot(): RideNotificationSnapshot? = activeSnapshot
    }
}
