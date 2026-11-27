package com.luxmaper.app.positioning

import com.luxmaper.app.model.DoorOpening
import com.luxmaper.app.model.FloorPlan
import com.luxmaper.app.model.Point2D
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Проверка пересечения шага со стенами плана этажа + «воронка» в дверные проёмы:
 * - Если шаг пытается пройти сквозь сплошную стену, но рядом (<= 0.55 м) есть дверной проём
 *   на той же линии стены, точка мягко смещается в проём и проходит в комнату.
 * - Иначе шаг мягко скользит вдоль стены, не выходя за границы помещения.
 */
object FloorPlanCollision {

    private const val DOOR_FUNNEL_RADIUS_METERS = 0.55f

    fun resolveStep(
        floorPlan: FloorPlan,
        from: Point2D,
        to: Point2D
    ): Point2D {
        if (!crossesAnyWall(floorPlan, from, to)) {
            return to
        }

        // 1. Проверяем, не целится ли пользователь в ближайший дверной проём
        val funneled = tryFunnelThroughNearbyDoor(floorPlan, from, to)
        if (funneled != null) {
            return funneled
        }

        // 2. Иначе скользим вдоль стены (только по X или только по Y)
        val slideX = Point2D(to.x, from.y)
        val slideY = Point2D(from.x, to.y)
        val canSlideX = !crossesAnyWall(floorPlan, from, slideX)
        val canSlideY = !crossesAnyWall(floorPlan, from, slideY)

        return when {
            canSlideX && !canSlideY -> slideX
            canSlideY && !canSlideX -> slideY
            canSlideX && canSlideY -> {
                if (hypot(slideX.x - to.x, slideX.y - to.y) <= hypot(slideY.x - to.x, slideY.y - to.y)) {
                    slideX
                } else {
                    slideY
                }
            }
            else -> from
        }
    }

    private fun tryFunnelThroughNearbyDoor(
        floorPlan: FloorPlan,
        from: Point2D,
        to: Point2D
    ): Point2D? {
        var bestTarget: Point2D? = null
        var bestDist = Float.MAX_VALUE

        for (door in floorPlan.doors) {
            val isVerticalDoor = abs(door.start.x - door.end.x) < 0.05f
            if (isVerticalDoor) {
                val doorX = door.start.x
                val crossedX = (from.x < doorX && to.x > doorX) || (from.x > doorX && to.x < doorX)
                if (!crossedX) continue

                val minY = minOf(door.start.y, door.end.y)
                val maxY = maxOf(door.start.y, door.end.y)
                val midY = (minY + maxY) / 2f
                val distToDoor = when {
                    to.y < minY -> minY - to.y
                    to.y > maxY -> to.y - maxY
                    else -> 0f
                }
                if (distToDoor <= DOOR_FUNNEL_RADIUS_METERS && distToDoor < bestDist) {
                    val candidate = Point2D(to.x, midY)
                    if (!crossesAnyWall(floorPlan, from, candidate)) {
                        bestDist = distToDoor
                        bestTarget = candidate
                    }
                }
            } else {
                val doorY = door.start.y
                val crossedY = (from.y < doorY && to.y > doorY) || (from.y > doorY && to.y < doorY)
                if (!crossedY) continue

                val minX = minOf(door.start.x, door.end.x)
                val maxX = maxOf(door.start.x, door.end.x)
                val midX = (minX + maxX) / 2f
                val distToDoor = when {
                    to.x < minX -> minX - to.x
                    to.x > maxX -> to.x - maxX
                    else -> 0f
                }
                if (distToDoor <= DOOR_FUNNEL_RADIUS_METERS && distToDoor < bestDist) {
                    val candidate = Point2D(midX, to.y)
                    if (!crossesAnyWall(floorPlan, from, candidate)) {
                        bestDist = distToDoor
                        bestTarget = candidate
                    }
                }
            }
        }
        return bestTarget
    }

    fun crossesAnyWall(floorPlan: FloorPlan, a: Point2D, b: Point2D): Boolean {
        for (wall in floorPlan.walls) {
            if (segmentsIntersect(a, b, wall.start, wall.end)) {
                return true
            }
        }
        return false
    }

    private fun segmentsIntersect(a: Point2D, b: Point2D, c: Point2D, d: Point2D): Boolean {
        val d1 = cross(c, d, a)
        val d2 = cross(c, d, b)
        val d3 = cross(a, b, c)
        val d4 = cross(a, b, d)

        if (((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) &&
            ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))
        ) {
            return true
        }
        return false
    }

    private fun cross(o: Point2D, a: Point2D, b: Point2D): Float {
        return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
    }
}
