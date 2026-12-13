package com.example.data.health

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseRoute
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SpeedRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Velocity
import com.example.domain.model.RecordedRide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class HealthConnectSyncManager(private val context: Context) {

    private val reader = HealthConnectReader(context)

    companion object {
        val WRITE_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getWritePermission(ExerciseSessionRecord::class),
            HealthPermission.PERMISSION_WRITE_EXERCISE_ROUTE,
            HealthPermission.getWritePermission(DistanceRecord::class),
            HealthPermission.getWritePermission(SpeedRecord::class),
            HealthPermission.getWritePermission(HeartRateRecord::class)
        )

        val READ_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getReadPermission(HeartRateRecord::class),
            HealthPermission.getReadPermission(RestingHeartRateRecord::class),
            HealthPermission.getReadPermission(ExerciseSessionRecord::class),
            HealthPermission.getReadPermission(DistanceRecord::class),
            HealthPermission.getReadPermission(SpeedRecord::class),
            HealthPermission.getReadPermission(ElevationGainedRecord::class),
            HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
            HealthPermission.getReadPermission(PowerRecord::class),
            HealthPermission.getReadPermission(StepsRecord::class)
        )

        val REQUIRED_PERMISSIONS: Set<String> = WRITE_PERMISSIONS + READ_PERMISSIONS

        val CORE_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getWritePermission(ExerciseSessionRecord::class),
            HealthPermission.getWritePermission(DistanceRecord::class)
        )

        val CORE_READ_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getReadPermission(HeartRateRecord::class),
            HealthPermission.getReadPermission(ExerciseSessionRecord::class)
        )
    }

    fun getAvailability(): HealthConnectAvailability {
        return when (HealthConnectClient.getSdkStatus(context)) {
            HealthConnectClient.SDK_AVAILABLE -> HealthConnectAvailability.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                HealthConnectAvailability.UPDATE_REQUIRED
            else -> HealthConnectAvailability.UNAVAILABLE
        }
    }

    private fun getClientOrNull(): HealthConnectClient? {
        return if (getAvailability() == HealthConnectAvailability.AVAILABLE) {
            HealthConnectClient.getOrCreate(context)
        } else {
            null
        }
    }

    suspend fun getStatus(): HealthConnectStatus = withContext(Dispatchers.IO) {
        val availability = getAvailability()
        if (availability != HealthConnectAvailability.AVAILABLE) {
            return@withContext HealthConnectStatus(availability, permissionsGranted = false)
        }
        val client = getClientOrNull()
            ?: return@withContext HealthConnectStatus(availability, permissionsGranted = false)
        val granted = getGrantedPermissionsSafe(client)
        val hasHrRead = granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))
        val hasExerciseRead = granted.contains(HealthPermission.getReadPermission(ExerciseSessionRecord::class))
        HealthConnectStatus(
            availability = availability,
            permissionsGranted = granted.containsAll(CORE_PERMISSIONS),
            readPermissionsGranted = hasHrRead || hasExerciseRead,
            hasHeartRateRead = hasHrRead,
            hasExerciseRead = hasExerciseRead
        )
    }

    suspend fun readConnectedSnapshot(): Result<ConnectedHealthSnapshot> = withContext(Dispatchers.IO) {
        val client = getClientOrNull()
            ?: return@withContext Result.failure(IllegalStateException("Health Connect is unavailable."))
        try {
            val granted = getGrantedPermissionsSafe(client)
            Result.success(reader.readConnectedSnapshot(client, granted))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun readLatestHeartRateSample(sinceMillis: Long): HealthHeartRatePoint? =
        withContext(Dispatchers.IO) {
            val client = getClientOrNull() ?: return@withContext null
            try {
                val granted = getGrantedPermissionsSafe(client)
                reader.readLatestHeartRateSample(client, granted, sinceMillis)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        }

    suspend fun enrichRideWithConnectedData(ride: RecordedRide): Result<RecordedRide> =
        withContext(Dispatchers.IO) {
            val client = getClientOrNull()
                ?: return@withContext Result.failure(IllegalStateException("Health Connect is unavailable."))
            try {
                val granted = getGrantedPermissionsSafe(client)
                Result.success(reader.enrichRide(client, granted, ride))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun readExternalCyclingSessions(daysBack: Long = 14L): Result<List<ExternalHealthRideSummary>> =
        withContext(Dispatchers.IO) {
            val client = getClientOrNull()
                ?: return@withContext Result.failure(IllegalStateException("Health Connect is unavailable."))
            try {
                val granted = getGrantedPermissionsSafe(client)
                Result.success(reader.readExternalCyclingSessions(client, granted, daysBack))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun syncRide(ride: RecordedRide): Result<String?> = withContext(Dispatchers.IO) {
        val client = getClientOrNull()
            ?: return@withContext Result.failure(
                IllegalStateException("Health Connect is not available on this device.")
            )

        try {
            val granted = getGrantedPermissionsSafe(client)
            if (!granted.contains(HealthPermission.getWritePermission(ExerciseSessionRecord::class))) {
                return@withContext Result.failure(
                    SecurityException("Health Connect exercise permission is not granted.")
                )
            }

            val startInstant = Instant.ofEpochMilli(ride.startTimeMillis)
            val endInstant = Instant.ofEpochMilli(
                ride.endTimeMillis.coerceAtLeast(ride.startTimeMillis + 1000L)
            )
            val zoneRules = ZoneId.systemDefault().rules
            val startOffset = zoneRules.getOffset(startInstant)
            val endOffset = zoneRules.getOffset(endInstant)

            val canWriteRoute = granted.contains(HealthPermission.PERMISSION_WRITE_EXERCISE_ROUTE)
            val canWriteSpeed = granted.contains(HealthPermission.getWritePermission(SpeedRecord::class))
            val canWriteHeartRate = granted.contains(HealthPermission.getWritePermission(HeartRateRecord::class))

            val orderedSamples = if ((canWriteRoute || canWriteSpeed || canWriteHeartRate) && ride.samples.isNotEmpty()) {
                ride.samples
                    .filter { it.timestampMillis in ride.startTimeMillis..ride.endTimeMillis }
                    .distinctBy { it.timestampMillis }
                    .sortedBy { it.timestampMillis }
            } else {
                emptyList()
            }

            val exerciseRoute = if (canWriteRoute && orderedSamples.size >= 2) {
                ExerciseRoute(
                    route = orderedSamples.map { sample ->
                        ExerciseRoute.Location(
                            time = Instant.ofEpochMilli(sample.timestampMillis),
                            latitude = sample.lat,
                            longitude = sample.lon,
                            altitude = sample.altitudeMeters?.let { Length.meters(it) }
                        )
                    }
                )
            } else {
                null
            }

            val notes = buildString {
                if (!ride.trailName.isNullOrBlank()) {
                    append("Trail: ${ride.trailName}. ")
                }
                append(
                    String.format(
                        Locale.US,
                        "Distance: %.2f mi, Avg: %.1f mph, Elev Gain: %.0f ft",
                        ride.distanceMiles,
                        ride.avgSpeedMph,
                        ride.elevationGainFeet
                    )
                )
                ride.avgHeartRateBpm?.let { avgHr ->
                    append(", Avg HR: $avgHr bpm")
                }
                append(" (Recorded with Singletrack)")
            }

            val recordsToInsert = mutableListOf<Record>()

            val sessionRecord = ExerciseSessionRecord(
                startTime = startInstant,
                startZoneOffset = startOffset,
                endTime = endInstant,
                endZoneOffset = endOffset,
                exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
                title = ride.title,
                notes = notes,
                exerciseRoute = exerciseRoute,
                metadata = Metadata.activelyRecorded(
                    device = Device(type = Device.TYPE_PHONE),
                    clientRecordId = "singletrack_session_${ride.id}"
                )
            )
            recordsToInsert.add(sessionRecord)

            val canWriteDistance = granted.contains(
                HealthPermission.getWritePermission(DistanceRecord::class)
            )
            if (canWriteDistance && ride.distanceMiles > 0.0) {
                recordsToInsert.add(
                    DistanceRecord(
                        startTime = startInstant,
                        startZoneOffset = startOffset,
                        endTime = endInstant,
                        endZoneOffset = endOffset,
                        distance = Length.meters(ride.distanceMiles * 1609.344),
                        metadata = Metadata.activelyRecorded(
                            device = Device(type = Device.TYPE_PHONE),
                            clientRecordId = "singletrack_distance_${ride.id}"
                        )
                    )
                )
            }

            if (canWriteSpeed) {
                val speedSamples = orderedSamples.filter { it.speedMps != null && it.speedMps >= 0f }
                if (speedSamples.isNotEmpty()) {
                    recordsToInsert.add(
                        SpeedRecord(
                            startTime = startInstant,
                            startZoneOffset = startOffset,
                            endTime = endInstant,
                            endZoneOffset = endOffset,
                            samples = speedSamples.map { sample ->
                                SpeedRecord.Sample(
                                    time = Instant.ofEpochMilli(sample.timestampMillis),
                                    speed = Velocity.metersPerSecond((sample.speedMps ?: 0f).toDouble())
                                )
                            },
                            metadata = Metadata.activelyRecorded(
                                device = Device(type = Device.TYPE_PHONE),
                                clientRecordId = "singletrack_speed_${ride.id}"
                            )
                        )
                    )
                }
            }

            if (canWriteHeartRate) {
                val hrSamples = orderedSamples.filter {
                    val hr = it.heartRateBpm
                    hr != null && hr > 0
                }
                if (hrSamples.isNotEmpty()) {
                    recordsToInsert.add(
                        HeartRateRecord(
                            startTime = startInstant,
                            startZoneOffset = startOffset,
                            endTime = endInstant,
                            endZoneOffset = endOffset,
                            samples = hrSamples.map { sample ->
                                HeartRateRecord.Sample(
                                    time = Instant.ofEpochMilli(sample.timestampMillis),
                                    beatsPerMinute = (sample.heartRateBpm ?: 0).toLong()
                                )
                            },
                            metadata = Metadata.activelyRecorded(
                                device = Device(type = Device.TYPE_PHONE),
                                clientRecordId = "singletrack_hr_${ride.id}"
                            )
                        )
                    )
                }
            }

            val response = client.insertRecords(recordsToInsert)
            Result.success(response.recordIdsList.firstOrNull())
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun getGrantedPermissionsSafe(client: HealthConnectClient): Set<String> {
        return try {
            client.permissionController.getGrantedPermissions()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun buildInstallHealthConnectIntent(): Intent {
        val uri =
            "market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding"
                .toUri()
        return Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.android.vending")
            putExtra("overlay", true)
            putExtra("callerId", context.packageName)
        }
    }

    fun buildOpenHealthConnectSettingsIntent(): Intent {
        return Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
    }

    fun buildOpenGoogleFitIntent(): Intent? {
        return context.packageManager.getLaunchIntentForPackage("com.google.android.apps.fitness")
    }
}
