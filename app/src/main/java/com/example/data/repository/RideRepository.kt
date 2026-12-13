package com.example.data.repository

import com.example.data.local.GeometrySerializer
import com.example.data.local.OfflineTrailDao
import com.example.data.local.RideEntity
import com.example.domain.model.CompletedTrailLog
import com.example.domain.model.GeoPoint
import com.example.domain.model.RecordedRide
import com.example.domain.model.Trail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

data class RideHistorySnapshot(
    val activeRides: List<RecordedRide>,
    val archivedRides: List<RecordedRide>,
    val allRides: List<RecordedRide>,
    val completedTrailLogs: List<CompletedTrailLog>
)

class RideRepository(
    private val dao: OfflineTrailDao
) {
    fun observeRecordedRides(): Flow<List<RecordedRide>> {
        return dao.observeRides()
            .map { list -> list.asSequence().filter { !it.isArchived }.map { it.toDomain() }.toList() }
            .flowOn(Dispatchers.Default)
    }

    fun observeRideHistorySnapshot(): Flow<RideHistorySnapshot> {
        return dao.observeRides()
            .map { list ->
                val allRides = list.map { it.toDomain() }
                val activeRides = ArrayList<RecordedRide>(allRides.size)
                val archivedRides = ArrayList<RecordedRide>()
                for (ride in allRides) {
                    if (ride.isArchived) archivedRides.add(ride) else activeRides.add(ride)
                }
                RideHistorySnapshot(
                    activeRides = activeRides,
                    archivedRides = archivedRides,
                    allRides = allRides,
                    completedTrailLogs = TrailLogAggregator.buildLogs(allRides)
                )
            }
            .flowOn(Dispatchers.Default)
    }

    suspend fun getOfflineTrailsNearRoute(routePoints: List<GeoPoint>): List<Trail> =
        withContext(Dispatchers.IO) {
            if (routePoints.isEmpty()) return@withContext emptyList()
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            for (pt in routePoints) {
                if (pt.lat < minLat) minLat = pt.lat
                if (pt.lat > maxLat) maxLat = pt.lat
                if (pt.lon < minLon) minLon = pt.lon
                if (pt.lon > maxLon) maxLon = pt.lon
            }
            val refLat = (minLat + maxLat) * 0.5
            val refLon = (minLon + maxLon) * 0.5
            val padDeg = 0.45
            dao.getCachedTrailsInBounds(
                minLat = (minLat - padDeg).coerceAtLeast(-90.0),
                maxLat = (maxLat + padDeg).coerceAtMost(90.0),
                minLon = (minLon - padDeg).coerceAtLeast(-180.0),
                maxLon = (maxLon + padDeg).coerceAtMost(180.0)
            )
                .distinctBy { it.osmKey }
                .map { it.toDomainTrail(refLat, refLon) }
        }

    suspend fun saveRide(ride: RecordedRide) = withContext(Dispatchers.IO) {
        dao.insertRide(ride.toEntity())
    }

    suspend fun markRideSynced(rideId: String, healthConnectSessionId: String?) =
        withContext(Dispatchers.IO) {
            dao.markRideSynced(rideId, healthConnectSessionId)
        }

    suspend fun setRideArchived(rideId: String, archived: Boolean) = withContext(Dispatchers.IO) {
        dao.setRideArchived(rideId, archived)
    }

    suspend fun deleteRide(rideId: String) = withContext(Dispatchers.IO) {
        dao.deleteRideById(rideId)
    }

    suspend fun getAllSavedRideIds(): Set<String> = withContext(Dispatchers.IO) {
        dao.getAllRideIds().toSet()
    }

    private fun RideEntity.toDomain(): RecordedRide = RecordedRide(
        id = id,
        title = title,
        trailName = trailName,
        startTimeMillis = startTimeMillis,
        endTimeMillis = endTimeMillis,
        durationSeconds = durationSeconds,
        distanceMiles = distanceMiles,
        avgSpeedMph = avgSpeedMph,
        maxSpeedMph = maxSpeedMph,
        elevationGainFeet = elevationGainFeet,
        routePoints = GeometrySerializer.decode(routeGeometryEncoded),
        samples = GeometrySerializer.decodeSamples(samplesEncoded),
        syncedToHealthConnect = syncedToHealthConnect,
        healthConnectSessionId = healthConnectSessionId,
        avgCadenceRpm = avgCadenceRpm,
        maxCadenceRpm = maxCadenceRpm,
        sensorName = sensorName,
        avgHeartRateBpm = avgHeartRateBpm,
        maxHeartRateBpm = maxHeartRateBpm,
        hrSensorName = hrSensorName,
        isArchived = isArchived,
        activeCaloriesKcal = activeCaloriesKcal,
        avgPowerWatts = avgPowerWatts,
        maxPowerWatts = maxPowerWatts,
        healthDataSourceLabel = healthDataSourceLabel
    )

    private fun RecordedRide.toEntity(): RideEntity = RideEntity(
        id = id,
        title = title,
        trailName = trailName,
        startTimeMillis = startTimeMillis,
        endTimeMillis = endTimeMillis,
        durationSeconds = durationSeconds,
        distanceMiles = distanceMiles,
        avgSpeedMph = avgSpeedMph,
        maxSpeedMph = maxSpeedMph,
        elevationGainFeet = elevationGainFeet,
        routeGeometryEncoded = GeometrySerializer.encode(routePoints),
        samplesEncoded = GeometrySerializer.encodeSamples(samples),
        syncedToHealthConnect = syncedToHealthConnect,
        healthConnectSessionId = healthConnectSessionId,
        avgCadenceRpm = avgCadenceRpm,
        maxCadenceRpm = maxCadenceRpm,
        sensorName = sensorName,
        avgHeartRateBpm = avgHeartRateBpm,
        maxHeartRateBpm = maxHeartRateBpm,
        hrSensorName = hrSensorName,
        isArchived = isArchived,
        activeCaloriesKcal = activeCaloriesKcal,
        avgPowerWatts = avgPowerWatts,
        maxPowerWatts = maxPowerWatts,
        healthDataSourceLabel = healthDataSourceLabel
    )
}
