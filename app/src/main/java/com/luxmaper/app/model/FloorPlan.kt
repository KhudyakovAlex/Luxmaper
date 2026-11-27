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
    /** Вторая известная точка для выравнивания оси («Конец кор.»), на прямой от старта. */
    val alignmentPoint: Point2D? = null,
    val testCheckpoints: List<RouteCheckpoint> = emptyList()
)

object SampleFloorPlans {

    /**
     * 2D-план в метрах по чертежу пользователя. Размеры комнат — внутренние (по рулетке),
     * все стены толщиной 0.10 м. Начало координат — внешний угол левой верхней стены.
     * Стены заданы осевыми линиями (рисуются штрихом 0.10 м), полигоны комнат — по внутренним граням.
     *
     * - Комната 1: 3.40 x 2.80 м (проём 0.80 м в коридор)
     * - Верхняя часть коридора между Комнатами 1 и 2: 2.80 м
     * - Комната 2: 4.00 x 2.80 м (проём 0.80 м)
     * - Комната 3: 4.80 x 3.50 м (проём 0.80 м, простенок снизу 0.35 м)
     * - Коридор: ширина 1.40 м
     * - Комната 4: 3.90 x 2.80 м (сдвинута вправо на 0.70 м от левой стены Комнаты 3),
     *   правая стена 1.90 м от нижней стены, выше неё проём 0.87 м в прихожую
     * - Прихожая у входа: 1.60 м, входная дверь 0.80 м по центру
     */
    fun userSketchPlan(): FloorPlan {
        val rooms = listOf(
            RoomZone(
                name = "Комната 1",
                polygon = listOf(
                    Point2D(0.10f, 0.10f),
                    Point2D(3.50f, 0.10f),
                    Point2D(3.50f, 2.90f),
                    Point2D(0.10f, 2.90f)
                ),
                labelPos = Point2D(1.80f, 1.50f),
                sizeHint = "3.4 × 2.8 м"
            ),
            RoomZone(
                name = "Комната 2",
                polygon = listOf(
                    Point2D(6.50f, 0.10f),
                    Point2D(10.50f, 0.10f),
                    Point2D(10.50f, 2.90f),
                    Point2D(6.50f, 2.90f)
                ),
                labelPos = Point2D(8.50f, 1.50f),
                sizeHint = "4.0 × 2.8 м"
            ),
            RoomZone(
                name = "Комната 3",
                polygon = listOf(
                    Point2D(0.10f, 3.00f),
                    Point2D(4.90f, 3.00f),
                    Point2D(4.90f, 6.50f),
                    Point2D(0.10f, 6.50f)
                ),
                labelPos = Point2D(2.50f, 4.75f),
                sizeHint = "4.8 × 3.5 м"
            ),
            RoomZone(
                name = "Комната 4",
                polygon = listOf(
                    Point2D(0.80f, 6.60f),
                    Point2D(4.70f, 6.60f),
                    Point2D(4.70f, 9.40f),
                    Point2D(0.80f, 9.40f)
                ),
                labelPos = Point2D(2.75f, 8.00f),
                sizeHint = "3.9 × 2.8 м"
            ),
            RoomZone(
                name = "Коридор",
                polygon = listOf(
                    Point2D(3.60f, 1.90f),
                    Point2D(6.40f, 1.90f),
                    Point2D(6.40f, 7.50f),
                    Point2D(4.75f, 7.50f),
                    Point2D(4.75f, 6.60f),
                    Point2D(5.00f, 6.60f),
                    Point2D(5.00f, 2.90f),
                    Point2D(3.60f, 2.90f)
                ),
                labelPos = Point2D(5.70f, 5.00f),
                sizeHint = "1.4 м"
            )
        )

        val walls = listOf(
            // Комната 1
            WallSegment(Point2D(0.05f, 0.05f), Point2D(3.55f, 0.05f)),
            WallSegment(Point2D(0.05f, 0.05f), Point2D(0.05f, 6.55f)), // общая левая стена Комнат 1 и 3
            WallSegment(Point2D(3.55f, 0.05f), Point2D(3.55f, 1.90f)),
            WallSegment(Point2D(3.55f, 2.70f), Point2D(3.55f, 2.95f)),

            // Верхняя стена коридора
            WallSegment(Point2D(3.55f, 1.85f), Point2D(6.45f, 1.85f)),

            // Комната 2
            WallSegment(Point2D(6.45f, 0.05f), Point2D(10.55f, 0.05f)),
            WallSegment(Point2D(10.55f, 0.05f), Point2D(10.55f, 2.95f)),
            WallSegment(Point2D(6.45f, 2.95f), Point2D(10.55f, 2.95f)),
            WallSegment(Point2D(6.45f, 0.05f), Point2D(6.45f, 1.90f)),

            // Комната 3 (верхняя стена общая с Комнатой 1 и нижней гранью верхней части коридора)
            WallSegment(Point2D(0.05f, 2.95f), Point2D(4.95f, 2.95f)),
            WallSegment(Point2D(0.05f, 6.55f), Point2D(4.95f, 6.55f)),
            WallSegment(Point2D(4.95f, 2.95f), Point2D(4.95f, 5.35f)),
            WallSegment(Point2D(4.95f, 6.15f), Point2D(4.95f, 6.55f)),

            // Правая стена коридора (продолжение левой стены Комнаты 2 под проёмом)
            WallSegment(Point2D(6.45f, 2.70f), Point2D(6.45f, 7.55f)),

            // Комната 4
            WallSegment(Point2D(4.75f, 6.55f), Point2D(4.75f, 6.63f)),
            WallSegment(Point2D(0.75f, 6.55f), Point2D(0.75f, 9.45f)),
            WallSegment(Point2D(0.75f, 9.45f), Point2D(4.75f, 9.45f)),
            WallSegment(Point2D(4.75f, 7.50f), Point2D(4.75f, 9.45f)),

            // Входная стена прихожей (1.60 м) с дверью 0.80 м
            WallSegment(Point2D(4.75f, 7.55f), Point2D(5.20f, 7.55f)),
            WallSegment(Point2D(6.00f, 7.55f), Point2D(6.45f, 7.55f))
        )

        val doors = listOf(
            DoorOpening(Point2D(3.55f, 1.90f), Point2D(3.55f, 2.70f), "0.8"),
            DoorOpening(Point2D(6.45f, 1.90f), Point2D(6.45f, 2.70f), "0.8"),
            DoorOpening(Point2D(4.95f, 5.35f), Point2D(4.95f, 6.15f), "0.8"),
            DoorOpening(Point2D(4.75f, 6.63f), Point2D(4.75f, 7.50f), "0.87"),
            DoorOpening(Point2D(5.20f, 7.55f), Point2D(6.00f, 7.55f), "0.8")
        )

        val dimensions = listOf(
            DimensionLabel(Point2D(0.10f, 0.10f), Point2D(3.50f, 0.10f), "3.40 м", -0.30f),
            DimensionLabel(Point2D(6.50f, 0.10f), Point2D(10.50f, 0.10f), "4.00 м", -0.30f),
            DimensionLabel(Point2D(3.60f, 1.90f), Point2D(6.40f, 1.90f), "2.80 м", -0.25f),
            DimensionLabel(Point2D(0.10f, 0.10f), Point2D(0.10f, 2.90f), "2.80 м", -0.40f),
            DimensionLabel(Point2D(0.10f, 3.00f), Point2D(0.10f, 6.50f), "3.50 м", -0.40f),
            DimensionLabel(Point2D(0.80f, 6.60f), Point2D(0.80f, 9.40f), "2.80 м", -0.40f),
            DimensionLabel(Point2D(0.80f, 9.40f), Point2D(4.70f, 9.40f), "3.90 м", 0.35f),
            DimensionLabel(Point2D(10.50f, 0.10f), Point2D(10.50f, 2.90f), "2.80 м", 0.40f),
            DimensionLabel(Point2D(4.80f, 7.60f), Point2D(6.40f, 7.60f), "1.60 м", 0.30f)
        )

        // Точки на внутренних гранях стен, по середине стены
        val testCheckpoints = listOf(
            RouteCheckpoint(1, Point2D(0.10f, 1.50f), "К1 левая стена"),
            RouteCheckpoint(2, Point2D(10.50f, 1.50f), "К2 правая стена"),
            RouteCheckpoint(3, Point2D(0.10f, 4.75f), "К3 левая стена"),
            RouteCheckpoint(4, Point2D(0.80f, 8.00f), "К4 левая стена")
        )

        return FloorPlan(
            id = "user_sketch_v2",
            name = "План этажа (по чертежу)",
            widthMeters = 10.60f,
            heightMeters = 9.50f,
            rooms = rooms,
            walls = walls,
            doors = doors,
            dimensions = dimensions,
            // Спиной к входной двери (внутренняя грань Y=7.50), телефон в 60 см от полотна, взгляд вдоль коридора (0°)
            suggestedStartPoint = Point2D(5.60f, 6.90f),
            suggestedStartHeadingDeg = 0f,
            // Центр коридора (X=5.70) напротив центров дверей Комнат 1 и 2
            alignmentPoint = Point2D(5.70f, 2.30f),
            testCheckpoints = testCheckpoints
        )
    }
}
