package com.example.data.repository

import java.util.Locale

/**
 * Builds lean, bbox-scoped Overpass QL queries for MTB trails.
 *
 * Separating way geometry (`out geom qt;`) from relation metadata (`out tags center qt;`)
 * and filtering paved urban greenways server-side prevents multi-megabyte relation payloads
 * and drastically cuts Overpass execution times in dense areas.
 */
internal object OverpassQueryBuilder {

    private const val NON_PAVED_PUBLIC_FILTER =
        """["surface"!~"^(asphalt|paved|concrete|paving_stones|cobblestone)$"]["access"!~"^(private|no)$"]["bicycle"!~"^(no|dismount)$"]"""

    fun buildHeaderAndFilter(
        lat: Double,
        lon: Double,
        radiusMiles: Double,
        timeoutSeconds: Int
    ): Pair<String, String> {
        val bbox = GeoUtils.computeBoundingBox(lat, lon, radiusMiles)
        return if (!bbox.crossesAntimeridian) {
            "[out:json][timeout:$timeoutSeconds][bbox:${bbox.toOverpassBboxString()}];" to ""
        } else {
            val latStr = String.format(Locale.US, "%.5f", lat)
            val lonStr = String.format(Locale.US, "%.5f", lon)
            val meters = (radiusMiles * 1609.344).toInt()
            "[out:json][timeout:$timeoutSeconds];" to "(around:$meters,$latStr,$lonStr)"
        }
    }

    fun buildPrimaryMtbQuery(
        lat: Double,
        lon: Double,
        includeGeometry: Boolean
    ): String {
        val timeout = if (includeGeometry) 8 else 6
        val (header, filter) = buildHeaderAndFilter(
            lat = lat,
            lon = lon,
            radiusMiles = GeoUtils.RADIUS_TWENTY_MILES,
            timeoutSeconds = timeout
        )
        return if (includeGeometry) {
            """
                $header
                (
                  way["route"="mtb"]$filter;
                  way["mtb:scale"]$filter;
                  way["mtb:scale:imba"]$filter;
                  way["mtb:type"]$filter;
                  way["mtb"~"^(yes|designated|official|permissive|trail)$"]$filter;
                  way["bicycle"="mtb"]$filter;
                  way["highway"="path"]["bicycle"="designated"]$NON_PAVED_PUBLIC_FILTER$filter;
                );
                out geom qt;
                relation["route"="mtb"]$filter;
                out tags center qt;
            """.trimIndent()
        } else {
            """
                $header
                (
                  relation["route"="mtb"]$filter;
                  way["route"="mtb"]$filter;
                  way["mtb:scale"]$filter;
                  way["mtb:scale:imba"]$filter;
                  way["mtb:type"]$filter;
                  way["mtb"~"^(yes|designated|official|permissive|trail)$"]$filter;
                  way["bicycle"="mtb"]$filter;
                  way["highway"="path"]["bicycle"="designated"]$NON_PAVED_PUBLIC_FILTER$filter;
                );
                out tags center qt;
            """.trimIndent()
        }
    }

    fun buildCoreMtbQuery(
        lat: Double,
        lon: Double,
        includeGeometry: Boolean
    ): String {
        val timeout = if (includeGeometry) 7 else 5
        val (header, filter) = buildHeaderAndFilter(
            lat = lat,
            lon = lon,
            radiusMiles = GeoUtils.RADIUS_TWENTY_MILES,
            timeoutSeconds = timeout
        )
        return if (includeGeometry) {
            """
                $header
                (
                  way["route"="mtb"]$filter;
                  way["mtb:scale"]$filter;
                  way["mtb:scale:imba"]$filter;
                  way["mtb:type"]$filter;
                  way["mtb"~"^(yes|designated|official|permissive|trail)$"]$filter;
                );
                out geom qt;
                relation["route"="mtb"]$filter;
                out tags center qt;
            """.trimIndent()
        } else {
            """
                $header
                (
                  relation["route"="mtb"]$filter;
                  way["route"="mtb"]$filter;
                  way["mtb:scale"]$filter;
                  way["mtb:scale:imba"]$filter;
                  way["mtb:type"]$filter;
                  way["mtb"~"^(yes|designated|official|permissive|trail)$"]$filter;
                );
                out tags center qt;
            """.trimIndent()
        }
    }

    fun buildSingletrackFallbackQuery(
        lat: Double,
        lon: Double,
        radiusMiles: Double = 14.0,
        includeGeometry: Boolean
    ): String {
        val timeout = if (includeGeometry) 6 else 5
        val (header, filter) = buildHeaderAndFilter(
            lat = lat,
            lon = lon,
            radiusMiles = radiusMiles,
            timeoutSeconds = timeout
        )
        val outClause = if (includeGeometry) "out geom qt;" else "out tags center qt;"
        val unpavedSurfaceFilter =
            """["surface"~"^(dirt|ground|earth|rock|gravel|unpaved|fine_gravel|compacted)$"]["bicycle"!~"^(no|dismount)$"]["access"!~"^(private|no)$"]"""
        return """
            $header
            (
              way["highway"="path"]["bicycle"~"^(yes|permissive)$"]["name"]$NON_PAVED_PUBLIC_FILTER$filter;
              way["highway"="track"]["name"]$NON_PAVED_PUBLIC_FILTER$filter;
              way["highway"="bridleway"]["bicycle"~"^(yes|designated|permissive)$"]["name"]$NON_PAVED_PUBLIC_FILTER$filter;
              way["highway"="path"]["name"]$unpavedSurfaceFilter$filter;
              way["highway"="cycleway"]["name"]$unpavedSurfaceFilter$filter;
              way["highway"="footway"]["bicycle"~"^(yes|designated|permissive)$"]["name"]$unpavedSurfaceFilter$filter;
            );
            $outClause
        """.trimIndent()
    }
}
