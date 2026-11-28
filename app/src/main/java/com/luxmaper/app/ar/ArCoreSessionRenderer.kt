package com.luxmaper.app.ar

import android.content.Context
import android.media.Image
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.Surface
import android.view.WindowManager
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import com.luxmaper.app.model.ArPose2D
import com.luxmaper.app.model.TrackingStatus
import com.luxmaper.app.positioning.CoordinateTransform
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

data class ArFrameUpdate(
    val status: TrackingStatus,
    val pose: ArPose2D?,
    val hintMessage: String?,
    val isDepthSupported: Boolean,
    val centerDepthMeters: Float?
)

/** Сырой кадр ARCore для лога сессии: полная 3D-поза камеры (если есть трекинг). */
data class ArRawFrame(
    val timestampNs: Long,
    val trackingState: TrackingState,
    val failureReason: TrackingFailureReason,
    val tx: Float,
    val ty: Float,
    val tz: Float,
    val qx: Float,
    val qy: Float,
    val qz: Float,
    val qw: Float
)

/**
 * Управляет ARCore Session внутри GLSurfaceView.Renderer:
 * - привязывает OES-текстуру камеры;
 * - включает ARCore Depth API (AUTOMATIC), если устройство поддерживает глубину;
 * - обновляет кадры ARCore;
 * - передаёт 2D-позу (X, Z, heading), статус трекинга и дистанцию до центра кадра в UI.
 */
class ArCoreSessionRenderer(
    private val context: Context,
    private val onFrameUpdate: (ArFrameUpdate) -> Unit
) : GLSurfaceView.Renderer {

    private val backgroundRenderer = BackgroundRenderer()

    @Volatile
    private var session: Session? = null

    @Volatile
    private var viewportChanged = false

    @Volatile
    private var viewportWidth = 0

    @Volatile
    private var viewportHeight = 0

    @Volatile
    private var textureAttached = false

    @Volatile
    private var depthSupported = false

    private var lastEmitTimeMs = 0L
    private var lastTrackingTimeMs = 0L
    private var lastGoodPose: ArPose2D? = null

    /** Вызывается на GL-потоке для каждого кадра камеры (без прореживания и гистерезиса). */
    @Volatile
    var rawFrameListener: ((ArRawFrame) -> Unit)? = null

    fun attachSession(newSession: Session) {
        session = newSession
        textureAttached = false
        viewportChanged = true
        lastTrackingTimeMs = 0L
        lastGoodPose = null
    }

    fun configureSession(arSession: Session) {
        depthSupported = false

        val config = Config(arSession).apply {
            // Горизонтальные плоскости помогают ARCore удерживать реальный масштаб по полу
            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
            // FIXED — рекомендованный режим для ARCore VIO (автофокус сбивает трекинг при подстройке линзы)
            focusMode = Config.FocusMode.FIXED
            // BLOCKING синхронизирует GL-рендер с частотой камеры (30 Гц) без холостого кручения на 120 Гц
            updateMode = Config.UpdateMode.BLOCKING
            lightEstimationMode = Config.LightEstimationMode.DISABLED
            depthMode = Config.DepthMode.DISABLED
        }
        arSession.configure(config)
    }

    fun detachSession() {
        session = null
        textureAttached = false
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.08f, 0.09f, 0.11f, 1.0f)
        backgroundRenderer.createOnGlThread()
        textureAttached = false
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        viewportWidth = width
        viewportHeight = height
        viewportChanged = true
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        val currentSession = session ?: return

        try {
            if (!textureAttached && backgroundRenderer.cameraTextureId != -1) {
                currentSession.setCameraTextureName(backgroundRenderer.cameraTextureId)
                textureAttached = true
            }

            if (viewportChanged && viewportWidth > 0 && viewportHeight > 0) {
                val rotation = getDisplayRotation()
                currentSession.setDisplayGeometry(rotation, viewportWidth, viewportHeight)
                viewportChanged = false
            }

            val frame = currentSession.update()
            backgroundRenderer.draw(frame)
            rawFrameListener?.let { listener -> emitRawFrame(frame, listener) }

            val now = System.currentTimeMillis()
            if (now - lastEmitTimeMs < 33L) return // ~30 Гц достаточно для плавного UI
            lastEmitTimeMs = now

            val camera = frame.camera
            when (camera.trackingState) {
                TrackingState.TRACKING -> {
                    val pose = camera.displayOrientedPose
                    val yAxis = pose.yAxis
                    val zAxis = pose.zAxis
                    val heading = CoordinateTransform.headingFromCameraAxes(
                        yAxis[0], yAxis[2],
                        zAxis[0], zAxis[2]
                    )
                    val centerDepth = if (depthSupported) readCenterDepthMeters(frame) else null
                    val arPose = ArPose2D(
                        x = pose.tx(),
                        z = pose.tz(),
                        headingRad = heading
                    )
                    lastTrackingTimeMs = now
                    lastGoodPose = arPose

                    onFrameUpdate(
                        ArFrameUpdate(
                            status = TrackingStatus.TRACKING,
                            pose = arPose,
                            hintMessage = null,
                            isDepthSupported = depthSupported,
                            centerDepthMeters = centerDepth
                        )
                    )
                }

                TrackingState.PAUSED -> {
                    // Гистерезис 1.5 сек: короткие сбои VIO не мигают шапкой и кнопкой «Старт»
                    if (lastTrackingTimeMs > 0L && now - lastTrackingTimeMs < 1500L) {
                        return
                    }
                    val hint = trackingFailureHint(camera.trackingFailureReason)
                    val status = if (camera.trackingFailureReason == TrackingFailureReason.NONE) {
                        TrackingStatus.INITIALIZING
                    } else {
                        TrackingStatus.PAUSED
                    }
                    onFrameUpdate(
                        ArFrameUpdate(
                            status = status,
                            pose = null,
                            hintMessage = hint,
                            isDepthSupported = depthSupported,
                            centerDepthMeters = null
                        )
                    )
                }

                TrackingState.STOPPED -> {
                    if (lastTrackingTimeMs > 0L && now - lastTrackingTimeMs < 1500L) {
                        return
                    }
                    onFrameUpdate(
                        ArFrameUpdate(
                            status = TrackingStatus.PAUSED,
                            pose = null,
                            hintMessage = "Трекинг ARCore остановлен",
                            isDepthSupported = depthSupported,
                            centerDepthMeters = null
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            // Игнорируем единичные сбои кадра при сворачивании/пересоздании поверхности
        }
    }

    private fun emitRawFrame(frame: Frame, listener: (ArRawFrame) -> Unit) {
        val camera = frame.camera
        val state = camera.trackingState
        val raw = if (state == TrackingState.TRACKING) {
            val p = camera.pose
            ArRawFrame(
                frame.timestamp, state, camera.trackingFailureReason,
                p.tx(), p.ty(), p.tz(), p.qx(), p.qy(), p.qz(), p.qw()
            )
        } else {
            ArRawFrame(
                frame.timestamp, state, camera.trackingFailureReason,
                Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN
            )
        }
        listener(raw)
    }

    /**
     * Считывает медиану глубины (в метрах) в области 3×3 вокруг центра кадра из DEPTH16.
     */
    private fun readCenterDepthMeters(frame: Frame): Float? {
        val depthImage: Image = try {
            frame.acquireDepthImage16Bits()
        } catch (_: NotYetAvailableException) {
            return null
        } catch (_: Throwable) {
            return null
        }

        return depthImage.use { img ->
            val width = img.width
            val height = img.height
            if (width < 3 || height < 3) return@use null

            val plane = img.planes[0]
            val buffer = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride

            val cx = width / 2
            val cy = height / 2
            val samplesMm = ArrayList<Int>(9)

            for (dy in -1..1) {
                for (dx in -1..1) {
                    val offset = (cy + dy) * rowStride + (cx + dx) * pixelStride
                    if (offset >= 0 && offset + 1 < buffer.limit()) {
                        val rawSample = buffer.getShort(offset).toInt()
                        val depthMm = rawSample and 0x1FFF
                        if (depthMm in 150..8000) {
                            samplesMm.add(depthMm)
                        }
                    }
                }
            }

            if (samplesMm.isEmpty()) {
                null
            } else {
                samplesMm.sort()
                samplesMm[samplesMm.size / 2] / 1000f
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getDisplayRotation(): Int {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return wm.defaultDisplay?.rotation ?: Surface.ROTATION_0
    }

    private fun trackingFailureHint(reason: TrackingFailureReason): String = when (reason) {
        TrackingFailureReason.INSUFFICIENT_LIGHT -> "Слишком темно для ARCore — включите свет"
        TrackingFailureReason.EXCESSIVE_MOTION -> "Слишком быстрое движение — двигайтесь плавнее"
        TrackingFailureReason.INSUFFICIENT_FEATURES -> "Наведите камеру на текстурированную поверхность (пол/мебель)"
        TrackingFailureReason.CAMERA_UNAVAILABLE -> "Камера занята другим приложением"
        TrackingFailureReason.BAD_STATE -> "Ошибка состояния ARCore — перезапустите сессию"
        TrackingFailureReason.NONE -> "Медленно поведите телефоном для инициализации ARCore..."
    }
}
