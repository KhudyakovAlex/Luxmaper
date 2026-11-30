package com.luxmaper.app.camera

data class MainCameraCandidate(
    val id: String,
    val focalMm: Float,
    val fovDeg: Float,
    val pixelCount: Int,
    val minAperture: Float,
    val hasManual: Boolean,
    val hasRaw: Boolean,
    val physical: Boolean
)

/**
 * Основная тыльная камера: не ширик (FOV от 88°) и не телеобъектив.
 * Если среди физических камер есть не-ширик, логические дубли отбрасываются.
 */
object MainCameraPicker {

    const val ULTRAWIDE_FOV_DEG = 88f
    private const val TELE_FOCAL_RATIO = 1.8f

    fun select(cameras: List<MainCameraCandidate>): MainCameraCandidate? {
        if (cameras.isEmpty()) return null
        val physical = cameras.filter { it.physical }
        val pool = if (physical.any { it.fovDeg < ULTRAWIDE_FOV_DEG }) physical else cameras
        val mains = pool.filter { it.fovDeg < ULTRAWIDE_FOV_DEG }
        if (mains.isEmpty()) return null
        val byFocal = mains.sortedBy { it.focalMm }
        val base = byFocal.first().focalMm
        val mainGroup = byFocal.filter { it.focalMm <= base * TELE_FOCAL_RATIO }
        return mainGroup.maxWithOrNull(
            compareBy<MainCameraCandidate> { it.hasRaw }
                .thenBy { it.hasManual }
                .thenBy { it.pixelCount }
                .thenByDescending { it.minAperture }
        )
    }
}
