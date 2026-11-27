package com.luxmaper.app.positioning

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

data class CameraIntrinsics(
    val width: Int,
    val height: Int,
    val fx: Float,
    val fy: Float,
    val cx: Float,
    val cy: Float,
    val sensorOrientationDeg: Int
)

data class Vec3(
    val x: Float,
    val y: Float,
    val z: Float
)

data class VoFrameDelta(
    val deltaEastMeters: Float,
    val deltaNorthMeters: Float,
    val matchedPatches: Int
)

/**
 * Визуально-инерциальная одометрия по плоскости пола (Gyro-compensated Floor Optical Flow).
 *
 * Идея:
 * 1. Широкоугольная тыльная камера (ширик) почти всегда видит пол в нижней части кадра.
 * 2. Аппаратный гироскоп (Game Rotation Vector) даёт точную матрицу ориентации R_t для каждого кадра.
 * 3. Для текстурированных патчей на полу предсказываем их положение в новом кадре с учётом поворота R_t,
 *    находим точное смещение (субпиксельный block-matching), проецируем оба луча на плоскость пола
 *    на высоте cameraHeightMeters — разность координат даёт ЧИСТОЕ перемещение в метрах (Восток, Север)
 *    без ложных сдвигов при поворотах на месте.
 */
class VisualOdometryTracker {

    @Volatile
    var cameraHeightMeters: Float = 0.90f

    private var prevLuma: ByteArray? = null
    private var prevR: FloatArray? = null

    fun reset() {
        prevLuma = null
        prevR = null
    }

    fun processFrame(
        luma: ByteArray,
        intrinsics: CameraIntrinsics,
        rotationMatrix: FloatArray
    ): VoFrameDelta {
        val lastLuma = prevLuma
        val lastR = prevR

        val currR = rotationMatrix.copyOf()

        if (lastLuma == null || lastR == null || lastLuma.size != luma.size) {
            prevLuma = luma.copyOf()
            prevR = currR
            return VoFrameDelta(0f, 0f, 0)
        }

        // Отсекаем кадры с резким поворотом (> ~4.5° за кадр): там rolling-shutter и рассинхрон
        // времени гироскопа с камерой дают ложные дуги на разворотах.
        val traceRel = (lastR[0] * currR[0] + lastR[3] * currR[3] + lastR[6] * currR[6]) +
            (lastR[1] * currR[1] + lastR[4] * currR[4] + lastR[7] * currR[7]) +
            (lastR[2] * currR[2] + lastR[5] * currR[5] + lastR[8] * currR[8])
        val cosAngle = ((traceRel - 1f) * 0.5f).coerceIn(-1f, 1f)
        if (cosAngle < 0.9969f) { // cos(4.5°) ≈ 0.9969
            prevLuma = luma.copyOf()
            prevR = currR
            return VoFrameDelta(0f, 0f, 0)
        }

        val w = intrinsics.width
        val h = intrinsics.height
        val patchRadius = 3
        val searchRadius = 7
        val baseMargin = patchRadius + searchRadius + 2
        // Обрезаем крайние ~18% ширика 120° (дисторсия + пальцы по краю кадра)
        val marginU = maxOf(baseMargin, (w * 18) / 100)
        val marginV = maxOf(baseMargin, (h * 15) / 100)

        val stepX = (w / 11).coerceAtLeast(9)
        val stepY = (h / 9).coerceAtLeast(9)

        val deltaEasts = ArrayList<Float>(40)
        val deltaNorths = ArrayList<Float>(40)

        var v = marginV
        while (v < h - marginV) {
            var u = marginU
            while (u < w - marginU) {
                val rDev1 = pixelToDeviceRay(u.toFloat(), v.toFloat(), intrinsics)
                val rWorld1 = multiplyMat3Vec3(lastR, rDev1)

                // Берём только лучи, направленные вниз к полу (минимум ~14° ниже горизонта)
                if (rWorld1.z < -0.24f) {
                    val textureScore = patchGradientScore(lastLuma, w, u, v, patchRadius)
                    if (textureScore >= MIN_TEXTURE_GRADIENT) {
                        // Предсказываем пиксель в новом кадре после поворота (компенсация гироскопа)
                        val rDevPred = multiplyMat3TransposeVec3(currR, rWorld1)
                        val predPx = deviceRayToPixel(rDevPred, intrinsics)
                        if (predPx != null) {
                            val predU = predPx.first.roundToInt()
                            val predV = predPx.second.roundToInt()

                            if (predU in baseMargin until (w - baseMargin) &&
                                predV in baseMargin until (h - baseMargin)
                            ) {
                                val match = matchPatchSubpixel(
                                    prev = lastLuma,
                                    curr = luma,
                                    width = w,
                                    u1 = u,
                                    v1 = v,
                                    centerU2 = predU,
                                    centerV2 = predV,
                                    patchRadius = patchRadius,
                                    searchRadius = searchRadius
                                )

                                if (match != null) {
                                    val rDev2 = pixelToDeviceRay(match.first, match.second, intrinsics)
                                    val rWorld2 = multiplyMat3Vec3(currR, rDev2)

                                    if (rWorld2.z < -0.20f) {
                                        val floor1 = projectWorldRayToFloor(rWorld1, cameraHeightMeters)
                                        val floor2 = projectWorldRayToFloor(rWorld2, cameraHeightMeters)
                                        if (floor1 != null && floor2 != null) {
                                            // Если камера сдвинулась на +Δ, точка на полу сдвинулась на -Δ
                                            val dEast = floor1.first - floor2.first
                                            val dNorth = floor1.second - floor2.second
                                            if (hypot(dEast, dNorth) <= MAX_SINGLE_PATCH_STEP_METERS) {
                                                deltaEasts.add(dEast)
                                                deltaNorths.add(dNorth)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                u += stepX
            }
            v += stepY
        }

        prevLuma = luma.copyOf()
        prevR = currR

        val count = deltaEasts.size
        if (count < MIN_MATCHED_PATCHES) {
            return VoFrameDelta(0f, 0f, count)
        }

        val medEast = median(deltaEasts)
        val medNorth = median(deltaNorths)
        val speed = hypot(medEast, medNorth)

        // Подавляем микрошум, когда пользователь стоит на месте
        if (speed < STILL_DEADZONE_METERS) {
            return VoFrameDelta(0f, 0f, count)
        }

        val clampedScale = if (speed > MAX_FRAME_DISPLACEMENT_METERS) {
            MAX_FRAME_DISPLACEMENT_METERS / speed
        } else {
            1f
        }

        return VoFrameDelta(
            deltaEastMeters = medEast * clampedScale,
            deltaNorthMeters = medNorth * clampedScale,
            matchedPatches = count
        )
    }

    private fun patchGradientScore(img: ByteArray, width: Int, cx: Int, cy: Int, r: Int): Int {
        var sum = 0
        for (dy in -r..r step 2) {
            val row = (cy + dy) * width
            for (dx in -r..r step 2) {
                val idx = row + cx + dx
                val gx = abs((img[idx + 1].toInt() and 0xFF) - (img[idx - 1].toInt() and 0xFF))
                val gy = abs((img[idx + width].toInt() and 0xFF) - (img[idx - width].toInt() and 0xFF))
                sum += gx + gy
            }
        }
        return sum
    }

    private fun matchPatchSubpixel(
        prev: ByteArray,
        curr: ByteArray,
        width: Int,
        u1: Int,
        v1: Int,
        centerU2: Int,
        centerV2: Int,
        patchRadius: Int,
        searchRadius: Int
    ): Pair<Float, Float>? {
        var bestSad = Int.MAX_VALUE
        var secondBestSad = Int.MAX_VALUE
        var bestDu = 0
        var bestDv = 0

        val gridSize = searchRadius * 2 + 1
        val sadGrid = IntArray(gridSize * gridSize)

        for (dv in -searchRadius..searchRadius) {
            for (du in -searchRadius..searchRadius) {
                val sad = computeSad(prev, curr, width, u1, v1, centerU2 + du, centerV2 + dv, patchRadius)
                sadGrid[(dv + searchRadius) * gridSize + (du + searchRadius)] = sad
                if (sad < bestSad) {
                    secondBestSad = bestSad
                    bestSad = sad
                    bestDu = du
                    bestDv = dv
                } else if (sad < secondBestSad) {
                    secondBestSad = sad
                }
            }
        }

        val patchPixels = (2 * patchRadius + 1) * (2 * patchRadius + 1)
        val meanAbsDiff = bestSad.toFloat() / patchPixels
        if (meanAbsDiff > MAX_MEAN_ABS_DIFF) return null

        // Отсекаем неоднозначные совпадения (на однотонной поверхности)
        if (abs(bestDu) == searchRadius || abs(bestDv) == searchRadius) return null

        // Субпиксельная параболическая интерполяция по X и Y
        val gx = bestDu + searchRadius
        val gy = bestDv + searchRadius
        val c = sadGrid[gy * gridSize + gx].toFloat()
        val l = sadGrid[gy * gridSize + (gx - 1)].toFloat()
        val r = sadGrid[gy * gridSize + (gx + 1)].toFloat()
        val t = sadGrid[(gy - 1) * gridSize + gx].toFloat()
        val b = sadGrid[(gy + 1) * gridSize + gx].toFloat()

        val denomX = 2f * (l - 2f * c + r)
        val subX = if (abs(denomX) > 1e-3f) ((l - r) / denomX).coerceIn(-0.5f, 0.5f) else 0f

        val denomY = 2f * (t - 2f * c + b)
        val subY = if (abs(denomY) > 1e-3f) ((t - b) / denomY).coerceIn(-0.5f, 0.5f) else 0f

        return (centerU2 + bestDu + subX) to (centerV2 + bestDv + subY)
    }

    private fun computeSad(
        prev: ByteArray,
        curr: ByteArray,
        width: Int,
        u1: Int,
        v1: Int,
        u2: Int,
        v2: Int,
        r: Int
    ): Int {
        var sad = 0
        for (dy in -r..r) {
            val row1 = (v1 + dy) * width + u1
            val row2 = (v2 + dy) * width + u2
            for (dx in -r..r) {
                val p1 = prev[row1 + dx].toInt() and 0xFF
                val p2 = curr[row2 + dx].toInt() and 0xFF
                sad += abs(p1 - p2)
            }
        }
        return sad
    }

    private fun median(values: MutableList<Float>): Float {
        values.sort()
        val mid = values.size / 2
        return if (values.size % 2 == 1) values[mid] else (values[mid - 1] + values[mid]) * 0.5f
    }

    companion object {
        private const val MIN_TEXTURE_GRADIENT = 140
        private const val MAX_MEAN_ABS_DIFF = 18.0f
        private const val MIN_MATCHED_PATCHES = 4
        private const val MAX_SINGLE_PATCH_STEP_METERS = 0.25f
        private const val MAX_FRAME_DISPLACEMENT_METERS = 0.14f
        private const val STILL_DEADZONE_METERS = 0.004f

        /**
         * Переводит пиксель (u, v) сенсора тыльной камеры в луч в системе координат устройства:
         * +X_dev = вправо, +Y_dev = вверх, -Z_dev = вперёд (взгляд тыльной камеры).
         */
        fun pixelToDeviceRay(u: Float, v: Float, intr: CameraIntrinsics): Vec3 {
            val nx = (u - intr.cx) / intr.fx
            val ny = (v - intr.cy) / intr.fy
            return when ((intr.sensorOrientationDeg % 360 + 360) % 360) {
                90 -> Vec3(x = -ny, y = -nx, z = -1f)
                270 -> Vec3(x = ny, y = nx, z = -1f)
                180 -> Vec3(x = -nx, y = ny, z = -1f)
                else -> Vec3(x = nx, y = -ny, z = -1f)
            }
        }

        /**
         * Обратная проекция луча из системы устройства в пиксель (u, v) сенсора.
         */
        fun deviceRayToPixel(rDev: Vec3, intr: CameraIntrinsics): Pair<Float, Float>? {
            if (rDev.z >= -0.1f) return null
            val invDepth = -1f / rDev.z
            val dx = rDev.x * invDepth
            val dy = rDev.y * invDepth
            val (nx, ny) = when ((intr.sensorOrientationDeg % 360 + 360) % 360) {
                90 -> -dy to -dx
                270 -> dy to dx
                180 -> -dx to dy
                else -> dx to -dy
            }
            return (nx * intr.fx + intr.cx) to (ny * intr.fy + intr.cy)
        }

        fun multiplyMat3Vec3(m: FloatArray, v: Vec3): Vec3 = Vec3(
            x = m[0] * v.x + m[1] * v.y + m[2] * v.z,
            y = m[3] * v.x + m[4] * v.y + m[5] * v.z,
            z = m[6] * v.x + m[7] * v.y + m[8] * v.z
        )

        fun multiplyMat3TransposeVec3(m: FloatArray, v: Vec3): Vec3 = Vec3(
            x = m[0] * v.x + m[3] * v.y + m[6] * v.z,
            y = m[1] * v.x + m[4] * v.y + m[7] * v.z,
            z = m[2] * v.x + m[5] * v.y + m[8] * v.z
        )

        /**
         * Пересечение мирового луча (X=Восток, Y=Север, Z=Вверх) с плоскостью пола Z = -heightMeters.
         */
        fun projectWorldRayToFloor(rWorld: Vec3, heightMeters: Float): Pair<Float, Float>? {
            if (rWorld.z >= -0.05f) return null
            val t = heightMeters / (-rWorld.z)
            if (t > 10f) return null
            return (rWorld.x * t) to (rWorld.y * t)
        }
    }
}
