package com.luxmaper.app.calibration

import android.content.Context

enum class CalibrationChannel(val prefsKey: String) {
    MAIN_50("points_v1_main50"),
    MAIN_90("points_v1_main90")
}

class CalibrationRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadPoints(channel: CalibrationChannel): List<CalibrationPoint> {
        val saved = CalibrationCurve.deserialize(prefs.getString(channel.prefsKey, "").orEmpty())
        if (saved.isNotEmpty()) return saved
        return if (channel == CalibrationChannel.MAIN_90) Main90Calibration.points() else emptyList()
    }

    fun savePoints(channel: CalibrationChannel, points: List<CalibrationPoint>) {
        prefs.edit().putString(channel.prefsKey, CalibrationCurve.serialize(points)).apply()
    }

    companion object {
        private const val PREFS_NAME = "luxmaper_main_calibration"
    }
}
