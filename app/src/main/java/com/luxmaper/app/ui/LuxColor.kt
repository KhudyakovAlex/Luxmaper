package com.luxmaper.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * Шкала освещённости для тепловой карты и маркеров замера:
 * 0 — синий, 50 — зелёный, 100 — жёлтый, 250 — оранжевый, 500+ — красный.
 */
object LuxColorScale {
    val stops: List<Pair<Float, Color>> = listOf(
        0f to Color(0xFF1D4ED8),
        50f to Color(0xFF16A34A),
        100f to Color(0xFFFACC15),
        250f to Color(0xFFF97316),
        500f to Color(0xFFDC2626)
    )

    private val stopLux = floatArrayOf(0f, 50f, 100f, 250f, 500f)
    private val stopR = intArrayOf(0x1D, 0x16, 0xFA, 0xF9, 0xDC)
    private val stopG = intArrayOf(0x4E, 0xA3, 0xCC, 0x73, 0x26)
    private val stopB = intArrayOf(0xD8, 0x4A, 0x15, 0x16, 0x26)

    fun color(lux: Float): Color {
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

    /** Быстрый расчёт ARGB Int без лишних аллокаций для пикселей тепловой карты. */
    fun argb(lux: Float, alpha: Int = 200): Int {
        val a = alpha.coerceIn(0, 255)
        val x = lux.coerceIn(stopLux.first(), stopLux.last())
        for (i in 0 until stopLux.lastIndex) {
            val start = stopLux[i]
            val end = stopLux[i + 1]
            if (x <= end) {
                val span = end - start
                val t = if (span <= 0f) 0f else (x - start) / span
                val r = (stopR[i] + (stopR[i + 1] - stopR[i]) * t + 0.5f).toInt()
                val g = (stopG[i] + (stopG[i + 1] - stopG[i]) * t + 0.5f).toInt()
                val b = (stopB[i] + (stopB[i + 1] - stopB[i]) * t + 0.5f).toInt()
                return (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val last = stopLux.lastIndex
        return (a shl 24) or (stopR[last] shl 16) or (stopG[last] shl 8) or stopB[last]
    }
}

fun luxCircleColor(lux: Float): Color = LuxColorScale.color(lux)
