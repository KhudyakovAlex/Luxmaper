package com.luxmaper.app.positioning

import com.luxmaper.app.model.ArPose2D
import com.luxmaper.app.model.DoorOpening
import com.luxmaper.app.model.FloorPlan
import com.luxmaper.app.model.Point2D
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Коррекция дрейфа ARCore по дверным проёмам плана.
 *
 * Когда трек на плане пересекает линию проёма, реальная точка прохода лежит внутри проёма
 * (человек с телефоном не проходит вплотную к косяку). Координата вдоль стены подтягивается
 * внутрь проёма — трансформация AR → план сдвигается, поворот и масштаб не меняются:
 * проём даёт только одну координату, и оценка угла по нескольким проёмам неустойчива.
 */
class DoorAnchoring(private val floorPlan: FloorPlan) {

    data class Correction(
        val transform: CoordinateTransform,
        val door: DoorOpening,
        val estimated: Point2D,
        val corrected: Point2D
    ) {
        val shiftMeters: Float get() = hypot(corrected.x - estimated.x, corrected.y - estimated.y)
    }

    private var lastAr: ArPose2D? = null
    private var lastPlan: Point2D? = null
    private val lastSnapMsByDoor = HashMap<Int, Long>()

    fun reset() {
        lastAr = null
        lastPlan = null
        lastSnapMsByDoor.clear()
    }

    /**
     * Вызывается на каждую новую позу ARCore. Возвращает новую трансформацию, если трек прошёл через проём.
     */
    fun update(transform: CoordinateTransform, arPose: ArPose2D, nowMs: Long): Correction? {
        val mapped = transform.arToPlan(arPose)
        val curr = Point2D(mapped.x, mapped.y)
        val prev = lastPlan
        val prevAr = lastAr
        lastPlan = curr
        lastAr = arPose
        if (prev == null || prevAr == null) return null

        for ((index, door) in floorPlan.doors.withIndex()) {
            val crossing = findCrossing(prev, curr, door) ?: continue
            val lastSnap = lastSnapMsByDoor[index]
            if (lastSnap != null && nowMs - lastSnap < DOOR_COOLDOWN_MS) continue
            val (t, estimated) = crossing
            val corrected = correctedDoorPoint(door, estimated)
            if (hypot(corrected.x - estimated.x, corrected.y - estimated.y) > MAX_SHIFT_METERS) {
                continue
            }
            lastSnapMsByDoor[index] = nowMs
            val arAtCrossing = ArPose2D(
                x = prevAr.x + (arPose.x - prevAr.x) * t,
                z = prevAr.z + (arPose.z - prevAr.z) * t,
                headingRad = arPose.headingRad
            )

            val newTransform = transform.copy(
                arOriginX = arAtCrossing.x,
                arOriginZ = arAtCrossing.z,
                planOriginX = corrected.x,
                planOriginY = corrected.y
            )
            val after = newTransform.arToPlan(arPose)
            lastPlan = Point2D(after.x, after.y)

            return Correction(newTransform, door, estimated, corrected)
        }
        return null
    }

    /** Параметр t на отрезке prev→curr и точка пересечения линии проёма (или null). */
    private fun findCrossing(prev: Point2D, curr: Point2D, door: DoorOpening): Pair<Float, Point2D>? {
        val vertical = isVertical(door)
        val line = if (vertical) door.start.x else door.start.y
        val a = if (vertical) prev.x else prev.y
        val b = if (vertical) curr.x else curr.y
        if ((a - line) * (b - line) > 0f || a == b) return null

        val t = ((line - a) / (b - a)).coerceIn(0f, 1f)
        val along = if (vertical) prev.y + (curr.y - prev.y) * t else prev.x + (curr.x - prev.x) * t
        val (lo, hi) = span(door)
        if (along < lo - SPAN_TOLERANCE_METERS || along > hi + SPAN_TOLERANCE_METERS) return null

        val point = if (vertical) Point2D(line, along) else Point2D(along, line)
        return t to point
    }

    private fun correctedDoorPoint(door: DoorOpening, estimated: Point2D): Point2D {
        val vertical = isVertical(door)
        val (lo, hi) = span(door)
        val center = (lo + hi) / 2f
        val width = hi - lo
        val margin = max(width / 2f - BODY_CLEARANCE_METERS, 0.05f)
        val along = if (vertical) estimated.y else estimated.x
        val pull = if (width <= NARROW_DOOR_METERS) NARROW_DOOR_CENTER_PULL else 0f
        val offset = (along - center).coerceIn(-margin, margin) * (1f - pull)
        val correctedAlong = center + offset
        return if (vertical) Point2D(estimated.x, correctedAlong) else Point2D(correctedAlong, estimated.y)
    }

    companion object {
        private const val DOOR_COOLDOWN_MS = 2000L
        private const val SPAN_TOLERANCE_METERS = 0.30f
        private const val MAX_SHIFT_METERS = 0.60f
        private const val BODY_CLEARANCE_METERS = 0.20f
        private const val NARROW_DOOR_METERS = 1.0f
        private const val NARROW_DOOR_CENTER_PULL = 0.5f

        private fun isVertical(door: DoorOpening) = abs(door.start.x - door.end.x) < 0.05f

        private fun span(door: DoorOpening): Pair<Float, Float> =
            if (isVertical(door)) {
                minOf(door.start.y, door.end.y) to maxOf(door.start.y, door.end.y)
            } else {
                minOf(door.start.x, door.end.x) to maxOf(door.start.x, door.end.x)
            }
    }
}
