package com.luxmaper.app.session

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.luxmaper.app.ar.ArRawFrame
import com.luxmaper.app.model.ArPose2D
import com.luxmaper.app.model.FloorPlan
import com.luxmaper.app.model.PlanPose2D
import com.luxmaper.app.model.Point2D
import com.luxmaper.app.positioning.CoordinateTransform
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * CSV-лог обхода: сырые кадры ARCore (FRAME), поза на плане (POSE) и события (EVENT).
 * Файлы: Android/data/com.luxmaper.app/files/sessions/session_yyyyMMdd_HHmmss.csv
 *
 * Колонки: t_ms,kind,name,ar_ts_ns,state,ar_x,ar_y,ar_z,qx,qy,qz,qw,plan_x,plan_y,plan_heading_deg,info
 * info — пары key=value через ';'.
 * Запись идёт в отдельном потоке, вызывать можно с любого потока.
 */
class SessionLogger private constructor(
    val file: File,
    private val writer: BufferedWriter
) {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SessionLogger").apply { isDaemon = true }
    }
    private val startMs = SystemClock.elapsedRealtime()
    private var lastFlushMs = 0L

    @Volatile
    private var closed = false

    fun logFrame(f: ArRawFrame) {
        write(
            row(
                kind = "FRAME",
                arTsNs = f.timestampNs.toString(),
                state = if (f.trackingState.name == "TRACKING") "TRACKING" else "${f.trackingState.name}/${f.failureReason.name}",
                ar = listOf(f.tx, f.ty, f.tz, f.qx, f.qy, f.qz, f.qw).map { fmt(it, 5) }
            )
        )
    }

    fun logPose(arPose: ArPose2D, planPose: PlanPose2D) {
        write(
            row(
                kind = "POSE",
                ar = listOf(fmt(arPose.x, 4), "", fmt(arPose.z, 4), "", "", "", ""),
                plan = planPose.let {
                    listOf(fmt(it.x, 3), fmt(it.y, 3), fmt(Math.toDegrees(it.headingRad.toDouble()).toFloat(), 1))
                }
            )
        )
    }

    fun logEvent(name: String, info: String = "", planPoint: Point2D? = null) {
        write(
            row(
                kind = "EVENT",
                name = name,
                plan = planPoint?.let { listOf(fmt(it.x, 3), fmt(it.y, 3), "") },
                info = info
            )
        )
    }

    /** Текущее преобразование AR → план (для офлайн-воспроизведения). */
    fun logTransform(reason: String, t: CoordinateTransform) {
        logEvent(
            "TRANSFORM",
            "reason=$reason;ar_origin_x=${fmt(t.arOriginX, 4)};ar_origin_z=${fmt(t.arOriginZ, 4)};" +
                "plan_origin_x=${fmt(t.planOriginX, 4)};plan_origin_y=${fmt(t.planOriginY, 4)};" +
                "rot_deg=${fmt(Math.toDegrees(t.rotationRad.toDouble()).toFloat(), 3)};scale=${fmt(t.scale, 4)}"
        )
    }

    fun flush() {
        if (closed) return
        executor.execute { runCatching { writer.flush() } }
    }

    fun close() {
        if (closed) return
        closed = true
        executor.execute {
            runCatching {
                writer.flush()
                writer.close()
            }
        }
        executor.shutdown()
    }

    private fun write(line: String) {
        if (closed) return
        executor.execute {
            runCatching {
                writer.write(line)
                writer.newLine()
                val now = SystemClock.elapsedRealtime()
                if (now - lastFlushMs > 2000L) {
                    writer.flush()
                    lastFlushMs = now
                }
            }
        }
    }

    private fun row(
        kind: String,
        name: String = "",
        arTsNs: String = "",
        state: String = "",
        ar: List<String> = List(7) { "" },
        plan: List<String>? = null,
        info: String = ""
    ): String {
        val t = SystemClock.elapsedRealtime() - startMs
        val planCols = plan ?: listOf("", "", "")
        return buildString {
            append(t).append(',').append(kind).append(',').append(name).append(',')
            append(arTsNs).append(',').append(state).append(',')
            ar.forEach { append(it).append(',') }
            planCols.forEach { append(it).append(',') }
            append(info.replace(',', ';'))
        }
    }

    companion object {
        private const val HEADER =
            "t_ms,kind,name,ar_ts_ns,state,ar_x,ar_y,ar_z,qx,qy,qz,qw,plan_x,plan_y,plan_heading_deg,info"

        fun start(context: Context, floorPlan: FloorPlan): SessionLogger? = runCatching {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "sessions").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "session_$stamp.csv")
            val writer = file.bufferedWriter()
            writer.write("# luxmaper session $stamp")
            writer.newLine()
            writer.write("# device=${Build.MANUFACTURER} ${Build.MODEL} android=${Build.VERSION.RELEASE} plan=${floorPlan.id}")
            writer.newLine()
            writer.write("# plan = plan_origin + R(rot) * (ar_xz - ar_origin) * scale; R = [[cos -sin] [sin cos]] над (dx; dz)")
            writer.newLine()
            writer.write(HEADER)
            writer.newLine()
            SessionLogger(file, writer)
        }.getOrNull()

        private fun fmt(v: Float, digits: Int): String =
            if (v.isNaN()) "" else String.format(Locale.US, "%.${digits}f", v)
    }
}
