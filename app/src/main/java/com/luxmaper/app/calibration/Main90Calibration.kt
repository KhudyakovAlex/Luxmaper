package com.luxmaper.app.calibration

/**
 * Точки основной камеры, 90% кадра, из OLD/Luxophone/calibration_backup.xml.
 * Точка 650 лк с id [X10_POINT_ID] хранится как 6500, как после правки Luxophone.
 */
object Main90Calibration {

    const val X10_POINT_ID = 1795537546308L
    private const val OUTLIER_POINT_ID = 1795536139392L

    fun points(): List<CalibrationPoint> {
        return RAW_BACKUP
            .filterNot { it.id == OUTLIER_POINT_ID }
            .map { pt ->
                if (pt.id == X10_POINT_ID && pt.referenceLux < 1000.0) {
                    pt.copy(referenceLux = pt.referenceLux * 10.0)
                } else {
                    pt
                }
            }
    }

    private val RAW_BACKUP = listOf(
        CalibrationPoint(1795536361538L, 3.085056167871247E-4, 3.0, 1795536361537L),
        CalibrationPoint(1795536583829L, 7.27732492094444E-4, 7.0, 1795536583829L),
        CalibrationPoint(1795536644705L, 0.002006101957197758, 20.0, 1795536644704L),
        CalibrationPoint(1795536704881L, 0.004378706349656618, 43.0, 1795536704880L),
        CalibrationPoint(1795535937660L, 0.010937831684626632, 116.0, 1795535937660L),
        CalibrationPoint(1795536750135L, 0.011710799085172304, 109.0, 1795536750135L),
        CalibrationPoint(1795536017517L, 0.01846067041551556, 180.0, 1795536017516L),
        CalibrationPoint(1795536057095L, 0.03765184263333706, 363.0, 1795536057095L),
        CalibrationPoint(1795537546308L, 0.7160833424580797, 650.0, 1795537546308L)
    )
}
