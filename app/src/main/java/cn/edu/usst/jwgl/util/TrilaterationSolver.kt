package cn.edu.usst.jwgl.util

import kotlin.math.*

/**
 * 畅课雷达点名 · 三点定位测距反解器 (Trilateration Solver)
 */
object TrilaterationSolver {

    private const val EARTH_RADIUS = 6378137.0
    const val MIN_ANCHOR_SEPARATION_METERS = 80.0
    const val MAX_REUSABLE_DISTANCE_METERS = 3000.0
    const val MIN_TRIANGLE_ALTITUDE_METERS = 40.0
    const val MAX_ACCEPTABLE_RMSE_METERS = 50.0

    data class AnchorObservation(
        val latitude: Double,
        val longitude: Double,
        val distanceMeters: Double,
        val name: String = ""
    )

    data class SolveResult(
        val latitude: Double,
        val longitude: Double,
        val residualRmse: Double
    )

    fun calculateDistanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val radLat1 = Math.toRadians(lat1)
        val radLat2 = Math.toRadians(lat2)
        val a = radLat1 - radLat2
        val b = Math.toRadians(lng1) - Math.toRadians(lng2)
        val s = 2 * asin(
            sqrt(
                sin(a / 2).pow(2) + cos(radLat1) * cos(radLat2) * sin(b / 2).pow(2)
            )
        )
        return s * EARTH_RADIUS
    }

    fun solve(observations: List<AnchorObservation>): SolveResult? {
        if (observations.size < 3) return null

        val p1 = observations[0]
        val lat0 = p1.latitude
        val lon0 = p1.longitude
        val r1 = p1.distanceMeters

        val radLat0 = Math.toRadians(lat0)
        val cosLat0 = cos(radLat0)

        fun toLocalPlane(lat: Double, lon: Double): Pair<Double, Double> {
            val dLat = Math.toRadians(lat - lat0)
            val dLon = Math.toRadians(lon - lon0)
            val y = dLat * EARTH_RADIUS
            val x = dLon * EARTH_RADIUS * cosLat0
            return Pair(x, y)
        }

        fun toGeoCoord(x: Double, y: Double): Pair<Double, Double> {
            val dLat = (y / EARTH_RADIUS) * 180.0 / Math.PI
            val dLon = (x / (EARTH_RADIUS * cosLat0)) * 180.0 / Math.PI
            return Pair(lat0 + dLat, lon0 + dLon)
        }

        val p2 = observations[1]
        val p3 = observations[2]

        val (x2, y2) = toLocalPlane(p2.latitude, p2.longitude)
        val (x3, y3) = toLocalPlane(p3.latitude, p3.longitude)
        val r2 = p2.distanceMeters
        val r3 = p3.distanceMeters

        val a11 = 2.0 * x2
        val a12 = 2.0 * y2
        val c1 = (r1.pow(2) - r2.pow(2)) + (x2.pow(2) + y2.pow(2))

        val a21 = 2.0 * x3
        val a22 = 2.0 * y3
        val c2 = (r1.pow(2) - r3.pow(2)) + (x3.pow(2) + y3.pow(2))

        val det = a11 * a22 - a12 * a21
        if (abs(det) < 1e-6) {
            if (observations.size > 3) {
                for (i in 3 until observations.size) {
                    val altP = observations[i]
                    val (altX, altY) = toLocalPlane(altP.latitude, altP.longitude)
                    val altR = altP.distanceMeters
                    val altA21 = 2.0 * altX
                    val altA22 = 2.0 * altY
                    val altC2 = (r1.pow(2) - altR.pow(2)) + (altX.pow(2) + altY.pow(2))
                    val altDet = a11 * altA22 - a12 * altA21
                    if (abs(altDet) >= 1e-6) {
                        val initX = (c1 * altA22 - altC2 * a12) / altDet
                        val initY = (a11 * altC2 - altA21 * c1) / altDet
                        return refineAndBuildResult(initX, initY, observations, ::toGeoCoord)
                    }
                }
            }
            return null
        }

        val initX = (c1 * a22 - c2 * a12) / det
        val initY = (a11 * c2 - a21 * c1) / det

        return refineAndBuildResult(initX, initY, observations, ::toGeoCoord)
    }

    private fun refineAndBuildResult(
        initX: Double,
        initY: Double,
        observations: List<AnchorObservation>,
        toGeoCoord: (Double, Double) -> Pair<Double, Double>
    ): SolveResult {
        var currX = initX
        var currY = initY

        val maxIterations = 15
        val learningRate = 0.3

        for (iter in 0 until maxIterations) {
            val (cLat, cLng) = toGeoCoord(currX, currY)
            var gradX = 0.0
            var gradY = 0.0

            for (obs in observations) {
                val d = calculateDistanceMeters(cLat, cLng, obs.latitude, obs.longitude)
                val diff = d - obs.distanceMeters

                if (d > 0.1) {
                    val dx = (cLng - obs.longitude) * Math.toRadians(1.0) * EARTH_RADIUS * cos(Math.toRadians(cLat))
                    val dy = (cLat - obs.latitude) * Math.toRadians(1.0) * EARTH_RADIUS
                    gradX += 2.0 * diff * (dx / d)
                    gradY += 2.0 * diff * (dy / d)
                }
            }

            val step = learningRate / (1.0 + iter * 0.1)
            currX -= step * (gradX / observations.size).coerceIn(-50.0, 50.0)
            currY -= step * (gradY / observations.size).coerceIn(-50.0, 50.0)
        }

        val (optLat, optLng) = toGeoCoord(currX, currY)

        var totalSqErr = 0.0
        for (obs in observations) {
            val d = calculateDistanceMeters(optLat, optLng, obs.latitude, obs.longitude)
            totalSqErr += (d - obs.distanceMeters).pow(2)
        }
        val rmse = sqrt(totalSqErr / observations.size)

        return SolveResult(optLat, optLng, rmse)
    }

    fun getCampusAnchors(
        buildings: List<CoordinateUtils.CampusBuilding>,
        classroom: String? = null,
        courseName: String? = null
    ): List<CoordinateUtils.CampusBuilding> {
        if (buildings.isEmpty()) return emptyList()
        val text = "${classroom.orEmpty()} ${courseName.orEmpty()}".lowercase()

        if (text.contains("1100") || text.contains("博学") || text.contains("格物") ||
            text.contains("达理") || text.contains("勤学") || text.contains("乐学")
        ) {
            val b1 = buildings.find { it.id == "b_1100_bx" }
            val b2 = buildings.find { it.id == "b_1100_dl" }
            val b3 = buildings.find { it.id == "b_1100_jt" }
            if (b1 != null && b2 != null && b3 != null) {
                return listOf(b1, b2, b3)
            }
        }

        if (text.contains("复兴")) {
            val fx = buildings.find { it.id == "b_fx_jxl" }
            if (fx != null) {
                return listOf(
                    fx.copy(id = "fx_a", name = "复兴路主楼", latitude = fx.latitude + 0.0010, longitude = fx.longitude),
                    fx.copy(id = "fx_b", name = "复兴路东侧", latitude = fx.latitude - 0.0005, longitude = fx.longitude + 0.0010),
                    fx.copy(id = "fx_c", name = "复兴路西侧", latitude = fx.latitude - 0.0005, longitude = fx.longitude - 0.0010)
                )
            }
        }

        val a1 = buildings.find { it.id == "b_516_1j_e" } ?: buildings[0]
        val a2 = buildings.find { it.id == "b_516_zh_a" } ?: buildings.getOrElse(3) { buildings.last() }
        val a3 = buildings.find { it.id == "b_516_4j_w" } ?: buildings.getOrElse(15) { buildings.last() }
        return listOf(a1, a2, a3).distinctBy { it.id }
    }

    fun tryAddObservation(observations: MutableList<AnchorObservation>, candidate: AnchorObservation): Boolean {
        if (!candidate.latitude.isFinite() || !candidate.longitude.isFinite() ||
            candidate.latitude !in -90.0..90.0 || candidate.longitude !in -180.0..180.0
        ) {
            return false
        }
        if (!candidate.distanceMeters.isFinite() ||
            candidate.distanceMeters < 0.0 ||
            candidate.distanceMeters > MAX_REUSABLE_DISTANCE_METERS
        ) {
            return false
        }
        val tooClose = observations.any { obs ->
            calculateDistanceMeters(
                obs.latitude, obs.longitude,
                candidate.latitude, candidate.longitude
            ) < MIN_ANCHOR_SEPARATION_METERS
        }
        if (tooClose) return false
        observations.add(candidate)
        return true
    }

    fun getCandidateAnchors(
        buildings: List<CoordinateUtils.CampusBuilding>,
        classroom: String? = null,
        courseName: String? = null
    ): List<CoordinateUtils.CampusBuilding> {
        val primary = getCampusAnchors(buildings, classroom, courseName)
        val targetCampus = primary.firstOrNull()?.campus
        val seenIds = primary.mapTo(mutableSetOf()) { it.id }
        val result = primary.toMutableList()
        if (targetCampus != null) {
            for (b in buildings) {
                if (b.campus == targetCampus && seenIds.add(b.id)) {
                    result.add(b)
                }
            }
        }
        return result
    }

    fun selectNextBestAnchor(
        observations: List<AnchorObservation>,
        candidates: List<CoordinateUtils.CampusBuilding>,
        excludedIds: Set<String> = emptySet()
    ): CoordinateUtils.CampusBuilding? {
        val eligible = candidates.filter { cand ->
            cand.id !in excludedIds && observations.all { obs ->
                calculateDistanceMeters(
                    cand.latitude, cand.longitude,
                    obs.latitude, obs.longitude
                ) >= MIN_ANCHOR_SEPARATION_METERS
            }
        }
        if (eligible.isEmpty()) return null
        if (observations.isEmpty()) return eligible.first()
        if (observations.size == 1) {
            val first = observations[0]
            return eligible.maxByOrNull {
                calculateDistanceMeters(it.latitude, it.longitude, first.latitude, first.longitude)
            }
        }

        val p1 = observations[0]
        val p2 = observations[1]
        val cosLat0 = cos(Math.toRadians(p1.latitude))
        fun toLocal(lat: Double, lon: Double): Pair<Double, Double> {
            val x = Math.toRadians(lon - p1.longitude) * EARTH_RADIUS * cosLat0
            val y = Math.toRadians(lat - p1.latitude) * EARTH_RADIUS
            return Pair(x, y)
        }

        val (x2, y2) = toLocal(p2.latitude, p2.longitude)
        val base = hypot(x2, y2)
        if (base <= 1e-3) return eligible.firstOrNull()

        var bestCand: CoordinateUtils.CampusBuilding? = null
        var maxArea = -1.0
        for (cand in eligible) {
            val (xc, yc) = toLocal(cand.latitude, cand.longitude)
            val area = 0.5 * abs(x2 * yc - y2 * xc)
            val altitude = (2.0 * area) / base
            if (altitude >= MIN_TRIANGLE_ALTITUDE_METERS && area > maxArea) {
                maxArea = area
                bestCand = cand
            }
        }
        return bestCand
    }

    fun isAcceptableSolution(result: SolveResult?, observations: List<AnchorObservation>): Boolean {
        if (result == null) return false
        if (!result.latitude.isFinite() || !result.longitude.isFinite() ||
            result.latitude !in -90.0..90.0 || result.longitude !in -180.0..180.0
        ) {
            return false
        }
        if (!result.residualRmse.isFinite() || result.residualRmse > MAX_ACCEPTABLE_RMSE_METERS) {
            return false
        }
        if (observations.isNotEmpty()) {
            val distFromFirst = calculateDistanceMeters(
                result.latitude, result.longitude,
                observations.first().latitude, observations.first().longitude
            )
            if (distFromFirst > MAX_REUSABLE_DISTANCE_METERS + 1000.0) {
                return false
            }
        }
        return true
    }
}
