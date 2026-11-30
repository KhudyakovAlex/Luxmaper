package com.luxophone.app.calibration

import android.content.Context

enum class CalibrationChannel(val prefsKey: String) {
    MAIN_50("points_v1_main50"),
    MAIN_90("points_v1_main90"),
    ULTRAWIDE("points_v1_ultrawide")
}

/**
 * Записанный разброс (%) по 10 замерам для одной из 7 секций шкалы 0..700 лк.
 */
data class SectorSpread(
    val spread50: Double,
    val spread90: Double,
    val spreadUw: Double
)

/**
 * Контрольный замер с эталонным люксметром для накопления статистики.
 */
data class VerificationRecord(
    val timestampMs: Long,
    val rawSignal: Double,
    val measuredLux: Double,
    val referenceLux: Double,
    val spreadPct: Double
)

class CalibrationRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadPoints(channel: CalibrationChannel): List<CalibrationPoint> {
        var serialized = prefs.getString(channel.prefsKey, null)
        if (serialized == null && channel == CalibrationChannel.MAIN_50) {
            serialized = prefs.getString(LEGACY_KEY_BACK, "")
        }
        return CalibrationCurve.deserialize(serialized.orEmpty())
    }

    fun savePoints(channel: CalibrationChannel, points: List<CalibrationPoint>) {
        val serialized = CalibrationCurve.serialize(points)
        prefs.edit().putString(channel.prefsKey, serialized).apply()
    }

    fun loadVotes(channel: CalibrationChannel): Int {
        return prefs.getInt("votes_${channel.name}", 0)
    }

    fun saveVotes(channel: CalibrationChannel, count: Int) {
        prefs.edit().putInt("votes_${channel.name}", count.coerceAtLeast(0)).apply()
    }

    fun loadSectorSpreads(): Map<Int, SectorSpread> {
        val raw = prefs.getString(KEY_SECTOR_SPREADS, "").orEmpty()
        if (raw.isBlank()) return emptyMap()
        val result = mutableMapOf<Int, SectorSpread>()
        raw.lineSequence().forEach { line ->
            val p = line.trim().split(';')
            if (p.size >= 4) {
                val idx = p[0].toIntOrNull()
                val s50 = p[1].toDoubleOrNull()
                val s90 = p[2].toDoubleOrNull()
                val sUw = p[3].toDoubleOrNull()
                if (idx != null && s50 != null && s90 != null && sUw != null) {
                    result[idx] = SectorSpread(s50, s90, sUw)
                }
            }
        }
        return result
    }

    fun saveSectorSpreads(map: Map<Int, SectorSpread>) {
        val encoded = map.entries.joinToString("\n") { (idx, s) ->
            "$idx;${s.spread50};${s.spread90};${s.spreadUw}"
        }
        prefs.edit().putString(KEY_SECTOR_SPREADS, encoded).apply()
    }

    fun loadVerificationLog(): List<VerificationRecord> {
        val raw = prefs.getString(KEY_VERIFICATION_LOG, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                val p = line.split(';')
                if (p.size < 5) return@mapNotNull null
                val ts = p[0].toLongOrNull() ?: return@mapNotNull null
                val rawSig = p[1].toDoubleOrNull() ?: return@mapNotNull null
                val meas = p[2].toDoubleOrNull() ?: return@mapNotNull null
                val ref = p[3].toDoubleOrNull() ?: return@mapNotNull null
                val spr = p[4].toDoubleOrNull() ?: 0.0
                VerificationRecord(ts, rawSig, meas, ref, spr)
            }
            .toList()
    }

    fun appendVerificationRecord(record: VerificationRecord): List<VerificationRecord> {
        val updated = loadVerificationLog() + record
        val encoded = updated.joinToString("\n") { r ->
            "${r.timestampMs};${r.rawSignal};${r.measuredLux};${r.referenceLux};${r.spreadPct}"
        }
        prefs.edit().putString(KEY_VERIFICATION_LOG, encoded).apply()
        return updated
    }

    companion object {
        private const val PREFS_NAME = "luxophone_calibration"
        private const val LEGACY_KEY_BACK = "points_v1_back"
        private const val KEY_SECTOR_SPREADS = "sector_spreads_v1"
        private const val KEY_VERIFICATION_LOG = "verification_log_v1"
    }
}
