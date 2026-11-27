package com.luxmaper.app.model

/**
 * Поза устройства в локальной системе координат ARCore (плоскость XZ, метры).
 * headingRad = 0 соответствует направлению взгляда вдоль -Z, +PI/2 — поворот по часовой (вправо).
 */
data class ArPose2D(
    val x: Float,
    val z: Float,
    val headingRad: Float
)

/**
 * Поза оператора на 2D-плане этажа (метры).
 * headingRad = 0 соответствует направлению вверх по плану (-Y), +PI/2 — вправо (+X).
 */
data class PlanPose2D(
    val x: Float,
    val y: Float,
    val headingRad: Float
)

data class MeasurementPoint(
    val id: Int,
    val position: Point2D,
    val timestampMs: Long,
    val lux: Float? = null, // Будет заполняться камерным люксометром на следующем этапе
    val targetCheckpointId: Int? = null,
    val errorMeters: Float? = null,
    val rawArPose: ArPose2D? = null
)

enum class TrackingStatus {
    INITIALIZING,
    TRACKING,
    PAUSED,
    UNAVAILABLE
}

enum class PositioningEngine {
    ARCORE,
    CAMERA_VIO,
    SENSORS_PDR
}

enum class CalibrationMode {
    ONE_POINT_HEADING,
    TWO_POINTS
}

data class CalibrationState(
    val isCalibrated: Boolean = false,
    val mode: CalibrationMode = CalibrationMode.ONE_POINT_HEADING,
    val selectedPlanPoint1: Point2D? = null,
    val selectedHeadingDeg: Float = 0f,
    val capturedArPoint1: ArPose2D? = null,
    val selectedPlanPoint2: Point2D? = null,
    val twoPointDistanceErrorMeters: Float? = null
)
