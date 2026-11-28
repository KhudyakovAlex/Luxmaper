package com.luxmaper.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * Цвет кружка замера. Шкала показа 0..1000 лк: синий → бирюзовый → зелёный → жёлтый → красный.
 * Выше 1000 лк остаётся красным. Это шкала экрана, не норматив.
 */
fun luxCircleColor(lux: Float): Color {
    val stops = listOf(
        0f to Color(0xFF1D4ED8),
        250f to Color(0xFF06B6D4),
        500f to Color(0xFF16A34A),
        750f to Color(0xFFFACC15),
        1000f to Color(0xFFDC2626)
    )
    val x = lux.coerceIn(stops.first().first, stops.last().first)
    for (i in 0 until stops.lastIndex) {
        val (start, startColor) = stops[i]
        val (end, endColor) = stops[i + 1]
        if (x <= end) {
            val span = end - start
            val t = if (span <= 0f) 0f else (x - start) / span
            return lerp(startColor, endColor, t)
        }
    }
    return stops.last().second
}
