package com.luxmaper.app.positioning

import com.luxmaper.app.model.ArPose2D
import com.luxmaper.app.model.PlanPose2D
import com.luxmaper.app.model.Point2D
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Преобразование координат из горизонтальной плоскости ARCore (X, Z)
 * в 2D-систему координат плана этажа (X вправо, Y вниз, метры).
 */
data class CoordinateTransform(
    val arOriginX: Float,
    val arOriginZ: Float,
    val planOriginX: Float,
    val planOriginY: Float,
    val rotationRad: Float,
    val scale: Float = 1f
) {
    private val cosR: Float = cos(rotationRad)
    private val sinR: Float = sin(rotationRad)

    fun arToPlan(arPose: ArPose2D): PlanPose2D {
        val dx = (arPose.x - arOriginX) * scale
        val dz = (arPose.z - arOriginZ) * scale
        val planX = planOriginX + dx * cosR - dz * sinR
        val planY = planOriginY + dx * sinR + dz * cosR
        val planHeading = normalizeAngleRad(arPose.headingRad + rotationRad)
        return PlanPose2D(planX, planY, planHeading)
    }

    companion object {
        /**
         * Привязка по 1 точке на плане + направлению взгляда (в градусах, 0° = вверх по плану, 90° = вправо).
         */
        fun fromOnePointAndHeading(
            arPose: ArPose2D,
            planPoint: Point2D,
            planHeadingDeg: Float,
            scale: Float = 1f
        ): CoordinateTransform {
            val planHeadingRad = Math.toRadians(planHeadingDeg.toDouble()).toFloat()
            val rot = normalizeAngleRad(planHeadingRad - arPose.headingRad)
            return CoordinateTransform(
                arOriginX = arPose.x,
                arOriginZ = arPose.z,
                planOriginX = planPoint.x,
                planOriginY = planPoint.y,
                rotationRad = rot,
                scale = scale
            )
        }

        /**
         * Привязка по 2 точкам с авто-калибровкой масштаба (компенсирует ошибку масштаба VIO).
         */
        fun fromTwoPointsWithScale(
            arPoint1: ArPose2D,
            arPoint2: ArPose2D,
            planPoint1: Point2D,
            planPoint2: Point2D
        ): CoordinateTransform? {
            val arDx = arPoint2.x - arPoint1.x
            val arDz = arPoint2.z - arPoint1.z
            val arDist = hypot(arDx, arDz)

            val planDx = planPoint2.x - planPoint1.x
            val planDy = planPoint2.y - planPoint1.y
            val planDist = hypot(planDx, planDy)

            if (arDist < 0.30f || planDist < 0.30f) {
                return null
            }

            val arAngle = atan2(arDx, -arDz)
            val planAngle = atan2(planDx, -planDy)
            val rot = normalizeAngleRad(planAngle - arAngle)
            val scale = (planDist / arDist).coerceIn(0.10f, 5.0f)

            return CoordinateTransform(
                arOriginX = arPoint1.x,
                arOriginZ = arPoint1.z,
                planOriginX = planPoint1.x,
                planOriginY = planPoint1.y,
                rotationRad = rot,
                scale = scale
            )
        }

        /**
         * Привязка по 2 точкам: вычисляет точный поворот по вектору между двумя точками.
         * Возвращает пару (трансформация, расхождение длины отрезка в метрах).
         */
        fun fromTwoPoints(
            arPoint1: ArPose2D,
            arPoint2: ArPose2D,
            planPoint1: Point2D,
            planPoint2: Point2D
        ): Pair<CoordinateTransform, Float>? {
            val arDx = arPoint2.x - arPoint1.x
            val arDz = arPoint2.z - arPoint1.z
            val arDist = hypot(arDx, arDz)

            val planDx = planPoint2.x - planPoint1.x
            val planDy = planPoint2.y - planPoint1.y
            val planDist = hypot(planDx, planDy)

            if (arDist < 0.30f || planDist < 0.30f) {
                return null
            }

            val arAngle = atan2(arDx, -arDz)
            val planAngle = atan2(planDx, -planDy)
            val rot = normalizeAngleRad(planAngle - arAngle)

            val transform = CoordinateTransform(
                arOriginX = arPoint1.x,
                arOriginZ = arPoint1.z,
                planOriginX = planPoint1.x,
                planOriginY = planPoint1.y,
                rotationRad = rot
            )
            return transform to (arDist - planDist)
        }

        /**
         * Извлекает угол взгляда в горизонтальной плоскости из ARCore camera zAxis.
         * В ARCore камера смотрит вдоль -Z, значит forward = (-zAxis[0], -zAxis[2]).
         */
        fun headingFromCameraZAxis(zAxisX: Float, zAxisZ: Float): Float {
            val forwardX = -zAxisX
            val forwardZ = -zAxisZ
            return atan2(forwardX, -forwardZ)
        }

        /**
         * Безгимбальный азимут в горизонтальной плоскости ARCore (X, Z) по displayOrientedPose:
         * вектор device(+Y − Z) стабилен и при вертикальном телефоне, и при наклоне к полу.
         */
        fun headingFromCameraAxes(
            yAxisX: Float,
            yAxisZ: Float,
            zAxisX: Float,
            zAxisZ: Float
        ): Float {
            val forwardX = yAxisX - zAxisX
            val forwardZ = yAxisZ - zAxisZ
            return if (forwardX * forwardX + forwardZ * forwardZ > 1e-6f) {
                atan2(forwardX, -forwardZ)
            } else {
                headingFromCameraZAxis(zAxisX, zAxisZ)
            }
        }

        fun normalizeAngleRad(angle: Float): Float {
            var a = angle
            val twoPi = (2.0 * PI).toFloat()
            while (a > PI) a -= twoPi
            while (a <= -PI) a += twoPi
            return a
        }
    }
}
