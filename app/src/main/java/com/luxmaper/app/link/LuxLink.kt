package com.luxmaper.app.link

import com.luxmaper.app.model.Point2D
import java.util.Locale
import java.util.UUID
import kotlin.math.hypot

/**
 * Запрос люкса ведущим телефоном у телефона-люксометра.
 * Ведущий пишет [REQUEST], люксометр отвечает числом или [NONE].
 */
object LuxLink {
    val SERVICE_UUID: UUID = UUID.fromString("8f3a1c20-6b5e-4d1a-9c77-2e6b0a4f91d3")
    const val SERVICE_NAME = "LuxmaperLux"
    const val REQUEST = "GET"
    const val NONE = "NONE"
    const val POLL_INTERVAL_MS = 2000L
    const val MIN_POINT_SPACING_METERS = 0.5f

    fun encode(lux: Float): String = String.format(Locale.US, "%.1f", lux)

    fun decode(line: String): Float? {
        val text = line.trim()
        if (text.isEmpty() || text == NONE) return null
        val value = text.toFloatOrNull() ?: return null
        if (!value.isFinite() || value < 0f || value > 200_000f) return null
        return value
    }

    fun shouldPlacePoint(
        last: Point2D?,
        current: Point2D,
        minMeters: Float = MIN_POINT_SPACING_METERS
    ): Boolean {
        if (last == null) return true
        return hypot(current.x - last.x, current.y - last.y) >= minMeters
    }
}

data class NearbyPhone(
    val name: String,
    val address: String
)
