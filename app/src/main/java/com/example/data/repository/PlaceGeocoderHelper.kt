package com.example.data.repository

import com.example.data.local.OfflineTrailDao
import com.example.data.remote.NominatimPlaceDto
import com.example.data.remote.NominatimService
import com.example.data.remote.PhotonFeature
import com.example.data.remote.PhotonService
import com.example.domain.model.LocationPlace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

internal class PlaceGeocoderHelper(
    private val offlineTrailDao: OfflineTrailDao,
    private val photonService: PhotonService,
    private val nominatimService: NominatimService,
    private val caches: TrailRepositoryCaches
) {
    suspend fun searchPlaces(query: String): Result<List<LocationPlace>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())

        val offlineMatches = try {
            offlineTrailDao.getAllRegionsOnce()
                .filter { it.name.contains(trimmed, ignoreCase = true) }
                .map { LocationPlace(name = "${it.name} (Offline)", lat = it.centerLat, lon = it.centerLon) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyList()
        }

        parseCoordinateQuery(trimmed)?.let { coordPlace ->
            val combined = deduplicatePlaces(listOf(coordPlace) + offlineMatches).take(MAX_PLACE_RESULTS)
            return Result.success(combined)
        }

        val cacheKey = trimmed.lowercase(Locale.US)
        val cached = caches.placeSearchCache[cacheKey]
        if (cached != null && (System.currentTimeMillis() - cached.timestampMillis) <= PLACE_CACHE_TTL_MS) {
            val combined = deduplicatePlaces(offlineMatches + cached.places).take(MAX_PLACE_RESULTS)
            return Result.success(combined)
        }

        return try {
            val (photonResult, nominatimResult) = coroutineScope {
                val photonDeferred = async {
                    try {
                        Result.success(
                            photonService.searchPlaces(query = trimmed).features.mapNotNull(::mapPhotonFeature)
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                val nominatimDeferred = async {
                    try {
                        Result.success(
                            nominatimService.searchPlaces(query = trimmed).mapNotNull(::mapNominatimDto)
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }

                // Wait for primary fast geocoder (Photon) first; only grant Nominatim a brief merge window
                // if Photon already succeeded so rate-limited Nominatim never stalls place search.
                val photonOutcome = photonDeferred.await()
                val photonHasResults = photonOutcome.getOrNull()?.isNotEmpty() == true
                val nominatimOutcome = if (photonHasResults) {
                    val quickMerged = withTimeoutOrNull(NOMINATIM_MERGE_GRACE_MS) {
                        nominatimDeferred.await()
                    }
                    if (quickMerged == null) {
                        nominatimDeferred.cancel()
                        Result.success(emptyList())
                    } else {
                        quickMerged
                    }
                } else {
                    nominatimDeferred.await()
                }
                photonOutcome to nominatimOutcome
            }

            val photonPlaces = photonResult.getOrElse { emptyList() }
            val nominatimPlaces = nominatimResult.getOrElse { emptyList() }
            val remotePlaces = deduplicatePlaces(photonPlaces + nominatimPlaces)

            if (photonResult.isFailure && nominatimPlaces.isEmpty() && offlineMatches.isEmpty()) {
                return Result.failure(
                    photonResult.exceptionOrNull()
                        ?: nominatimResult.exceptionOrNull()
                        ?: IllegalStateException("Location search failed")
                )
            }

            if (remotePlaces.isNotEmpty()) {
                caches.placeSearchCache[cacheKey] = TrailRepositoryCaches.CachedPlaceEntry(
                    places = remotePlaces,
                    timestampMillis = System.currentTimeMillis()
                )
            }

            val combined = deduplicatePlaces(offlineMatches + remotePlaces).take(MAX_PLACE_RESULTS)
            Result.success(combined)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (offlineMatches.isNotEmpty()) {
                Result.success(offlineMatches.take(MAX_PLACE_RESULTS))
            } else {
                Result.failure(e)
            }
        }
    }

    private fun mapPhotonFeature(feature: PhotonFeature): LocationPlace? {
        val coords = feature.geometry?.coordinates ?: return null
        if (coords.size < 2) return null
        val lon = coords[0]
        val lat = coords[1]
        if (!lat.isFinite() || !lon.isFinite()) return null
        val props = feature.properties ?: return null
        val parts = listOfNotNull(
            props.name?.takeIf { it.isNotBlank() },
            props.city?.takeIf { it.isNotBlank() },
            props.county?.takeIf { it.isNotBlank() }?.takeIf { props.city.isNullOrBlank() && props.name != it },
            props.state?.takeIf { it.isNotBlank() } ?: props.country?.takeIf { it.isNotBlank() }
        ).distinct()
        val label = parts.take(3).joinToString(", ").ifBlank {
            String.format(Locale.US, "%.3f°, %.3f°", lat, lon)
        }
        return LocationPlace(name = label, lat = lat, lon = lon, isCurrentGps = false)
    }

    private fun mapNominatimDto(dto: NominatimPlaceDto): LocationPlace? {
        val lat = dto.lat.toDoubleOrNull() ?: return null
        val lon = dto.lon.toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        val address = dto.address
        val cleanName = if (!address.isNullOrEmpty()) {
            val primary = address["tourism"]
                ?: address["leisure"]
                ?: address["park"]
                ?: address["natural"]
                ?: address["city"]
                ?: address["town"]
                ?: address["village"]
                ?: address["hamlet"]
                ?: address["county"]
            val locality = address["city"] ?: address["town"] ?: address["village"]
            val region = address["state"] ?: address["country"]
            listOfNotNull(
                primary?.takeIf { it.isNotBlank() },
                locality?.takeIf { it.isNotBlank() && it != primary },
                region?.takeIf { it.isNotBlank() && it != primary }
            ).distinct().take(3).joinToString(", ")
        } else {
            ""
        }.ifBlank {
            dto.displayName
                .split(",")
                .take(2)
                .joinToString(", ") { it.trim() }
        }
        return LocationPlace(name = cleanName, lat = lat, lon = lon, isCurrentGps = false)
    }

    private fun deduplicatePlaces(places: List<LocationPlace>): List<LocationPlace> {
        val deduped = ArrayList<LocationPlace>(places.size)
        for (candidate in places) {
            val alreadyPresent = deduped.any { existing ->
                existing.name.equals(candidate.name, ignoreCase = true) ||
                    GeoUtils.haversineMiles(existing.lat, existing.lon, candidate.lat, candidate.lon) < 0.5
            }
            if (!alreadyPresent) {
                deduped.add(candidate)
            }
        }
        return deduped
    }

    companion object {
        private const val PLACE_CACHE_TTL_MS = 10 * 60_000L
        private const val MAX_PLACE_RESULTS = 10
        private const val NOMINATIM_MERGE_GRACE_MS = 350L

        private val COORDINATE_QUERY_REGEX = Regex(
            """^\s*(-?\d{1,2}(?:\.\d+)?)\s*[,;\s]\s*(-?\d{1,3}(?:\.\d+)?)\s*$"""
        )

        fun parseCoordinateQuery(query: String): LocationPlace? {
            val match = COORDINATE_QUERY_REGEX.matchEntire(query) ?: return null
            val lat = match.groupValues[1].toDoubleOrNull() ?: return null
            val lon = match.groupValues[2].toDoubleOrNull() ?: return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            val label = String.format(Locale.US, "Coordinates (%.4f°, %.4f°)", lat, lon)
            return LocationPlace(name = label, lat = lat, lon = lon, isCurrentGps = false)
        }
    }
}
