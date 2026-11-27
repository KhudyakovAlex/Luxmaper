package com.luxmaper.app.model

data class Point2D(
    val x: Float,
    val y: Float
)

data class WallSegment(
    val start: Point2D,
    val end: Point2D
)

data class DoorOpening(
    val start: Point2D,
    val end: Point2D,
    val label: String = ""
)

data class RoomZone(
    val name: String,
    val polygon: List<Point2D>,
    val labelPos: Point2D,
    val sizeHint: String = ""
)

data class DimensionLabel(
    val start: Point2D,
    val end: Point2D,
    val text: String,
    val offsetMeters: Float = 0.25f
)

data class RouteCheckpoint(
    val id: Int,
    val position: Point2D,
    val title: String
)

data class FloorPlan(
    val id: String,
    val name: String,
    val widthMeters: Float,
    val heightMeters: Float,
    val rooms: List<RoomZone>,
    val walls: List<WallSegment>,
    val doors: List<DoorOpening>,
    val dimensions: List<DimensionLabel>,
    val suggestedStartPoint: Point2D,
    val suggestedStartHeadingDeg: Float = 0f,
    val testCheckpoints: List<RouteCheckpoint> = emptyList()
)

object SampleFloorPlans {

    /**
     * Точный 2D-план в метрах по чертежу пользователя:
     * - Верхняя левая комната: 3.40 x 2.80 м (проём 0.80 м)
     * - Верхняя стена коридора: 2.80 м
     * - Верхняя правая комната: 4.00 x 2.80 м (проём 0.80 м)
     * - Средняя левая комната: 4.80 x 3.50 м (проём 1.60 м, простенок снизу 0.70 м)
     * - Нижняя левая комната: 3.90 x 2.80 м (сдвинута вправо на 0.70 м от левой стены)
     * - Уступ снизу до входа (проём 0.80 м в нише 1.60 м): 1.90 м от нижней стены
     */
    fun userSketchPlan(): FloorPlan {
        val rooms = listOf(
            RoomZone(
                name = "Комната 1",
                polygon = listOf(
                    Point2D(0.00f, 0.00f),
                    Point2D(3.40f, 0.00f),
                    Point2D(3.40f, 2.80f),
                    Point2D(0.00f, 2.80f)
                ),
                labelPos = Point2D(1.70f, 1.40f),
                sizeHint = "3.4 × 2.8 м"
            ),
            RoomZone(
                name = "Комната 2",
                polygon = listOf(
                    Point2D(6.20f, 0.00f),
                    Point2D(10.20f, 0.00f),
                    Point2D(10.20f, 2.80f),
                    Point2D(6.20f, 2.80f)
                ),
                labelPos = Point2D(8.20f, 1.40f),
                sizeHint = "4.0 × 2.8 м"
            ),
            RoomZone(
                name = "Комната 3",
                polygon = listOf(
                    Point2D(0.00f, 2.80f),
                    Point2D(4.80f, 2.80f),
                    Point2D(4.80f, 6.30f),
                    Point2D(0.00f, 6.30f)
                ),
                labelPos = Point2D(2.40f, 4.55f),
                sizeHint = "4.8 × 3.5 м"
            ),
            RoomZone(
                name = "Комната 4",
                polygon = listOf(
                    Point2D(0.70f, 6.30f),
                    Point2D(4.60f, 6.30f),
                    Point2D(4.60f, 9.10f),
                    Point2D(0.70f, 9.10f)
                ),
                labelPos = Point2D(2.65f, 7.70f),
                sizeHint = "3.9 × 2.8 м"
            ),
            RoomZone(
                name = "Коридор",
                polygon = listOf(
                    Point2D(3.40f, 1.80f),
                    Point2D(6.20f, 1.80f),
                    Point2D(6.20f, 7.20f),
                    Point2D(4.60f, 7.20f),
                    Point2D(4.60f, 6.30f),
                    Point2D(4.80f, 6.30f),
                    Point2D(4.80f, 2.80f),
                    Point2D(3.40f, 2.80f)
                ),
                labelPos = Point2D(5.50f, 4.80f),
                sizeHint = "1.4 м"
            )
        )

        val walls = listOf(
            // Верхняя левая комната (3.40 x 2.80)
            WallSegment(Point2D(0.00f, 0.00f), Point2D(3.40f, 0.00f)),
            WallSegment(Point2D(0.00f, 0.00f), Point2D(0.00f, 2.80f)),
            WallSegment(Point2D(3.40f, 0.00f), Point2D(3.40f, 1.80f)),
            WallSegment(Point2D(3.40f, 2.60f), Point2D(3.40f, 2.80f)),

            // Верхняя стена коридора (2.80)
            WallSegment(Point2D(3.40f, 1.80f), Point2D(6.20f, 1.80f)),

            // Верхняя правая комната (4.00 x 2.80)
            WallSegment(Point2D(6.20f, 0.00f), Point2D(10.20f, 0.00f)),
            WallSegment(Point2D(10.20f, 0.00f), Point2D(10.20f, 2.80f)),
            WallSegment(Point2D(6.20f, 2.80f), Point2D(10.20f, 2.80f)),
            WallSegment(Point2D(6.20f, 0.00f), Point2D(6.20f, 1.80f)),
            WallSegment(Point2D(6.20f, 2.60f), Point2D(6.20f, 2.80f)),

            // Средняя левая комната (4.80 x 3.50)
            WallSegment(Point2D(0.00f, 2.80f), Point2D(4.80f, 2.80f)),
            WallSegment(Point2D(0.00f, 2.80f), Point2D(0.00f, 6.30f)),
            WallSegment(Point2D(0.00f, 6.30f), Point2D(4.80f, 6.30f)),
            WallSegment(Point2D(4.80f, 2.80f), Point2D(4.80f, 4.00f)),
            WallSegment(Point2D(4.80f, 5.60f), Point2D(4.80f, 6.30f)),

            // Правая стена коридора
            WallSegment(Point2D(6.20f, 2.80f), Point2D(6.20f, 7.20f)),

            // Нижняя левая комната (3.90 x 2.80, сдвиг 0.70 вправо, уступ справа 1.90)
            WallSegment(Point2D(0.70f, 6.30f), Point2D(0.70f, 9.10f)),
            WallSegment(Point2D(0.70f, 9.10f), Point2D(4.60f, 9.10f)),
            WallSegment(Point2D(4.60f, 7.20f), Point2D(4.60f, 9.10f)),

            // Нижняя стена коридора с входным проёмом 0.80 м (общая ширина 1.60 м)
            WallSegment(Point2D(4.60f, 7.20f), Point2D(5.00f, 7.20f)),
            WallSegment(Point2D(5.80f, 7.20f), Point2D(6.20f, 7.20f))
        )

        val doors = listOf(
            DoorOpening(Point2D(3.40f, 1.80f), Point2D(3.40f, 2.60f), "0.8"),
            DoorOpening(Point2D(6.20f, 1.80f), Point2D(6.20f, 2.60f), "0.8"),
            DoorOpening(Point2D(4.80f, 4.00f), Point2D(4.80f, 5.60f), "1.6"),
            DoorOpening(Point2D(5.00f, 7.20f), Point2D(5.80f, 7.20f), "0.8")
        )

        val dimensions = listOf(
            DimensionLabel(Point2D(0.00f, 0.00f), Point2D(3.40f, 0.00f), "3.40 м", -0.25f),
            DimensionLabel(Point2D(6.20f, 0.00f), Point2D(10.20f, 0.00f), "4.00 м", -0.25f),
            DimensionLabel(Point2D(3.40f, 1.80f), Point2D(6.20f, 1.80f), "2.80 м", -0.20f),
            DimensionLabel(Point2D(0.00f, 0.00f), Point2D(0.00f, 2.80f), "2.80 м", -0.35f),
            DimensionLabel(Point2D(0.00f, 2.80f), Point2D(0.00f, 6.30f), "3.50 м", -0.35f),
            DimensionLabel(Point2D(0.70f, 6.30f), Point2D(0.70f, 9.10f), "2.80 м", -0.35f),
            DimensionLabel(Point2D(0.70f, 9.10f), Point2D(4.60f, 9.10f), "3.90 м", 0.30f),
            DimensionLabel(Point2D(10.20f, 0.00f), Point2D(10.20f, 2.80f), "2.80 м", 0.35f),
            DimensionLabel(Point2D(4.60f, 7.20f), Point2D(6.20f, 7.20f), "1.60 м", 0.30f)
        )

        val testCheckpoints = listOf(
            RouteCheckpoint(1, Point2D(0.00f, 1.40f), "К1 левая стена"),
            RouteCheckpoint(2, Point2D(10.20f, 1.40f), "К2 правая стена"),
            RouteCheckpoint(3, Point2D(0.00f, 4.55f), "К3 левая стена"),
            RouteCheckpoint(4, Point2D(0.70f, 7.70f), "К4 левая стена")
        )

        return FloorPlan(
            id = "user_sketch_v1",
            name = "План этажа (по чертежу)",
            widthMeters = 10.20f,
            heightMeters = 9.10f,
            rooms = rooms,
            walls = walls,
            doors = doors,
            dimensions = dimensions,
            // Стартовая точка: спиной к входной двери (Y=7.20), телефон в 60 см от полотна (Y=6.60), взгляд вдоль коридора (0°)
            suggestedStartPoint = Point2D(5.40f, 6.60f),
            suggestedStartHeadingDeg = 0f,
            testCheckpoints = testCheckpoints
        )
    }
}
