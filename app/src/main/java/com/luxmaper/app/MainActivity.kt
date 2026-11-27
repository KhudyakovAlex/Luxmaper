package com.luxmaper.app

import android.Manifest
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Session
import com.google.ar.core.exceptions.UnavailableException
import com.luxmaper.app.ar.ArCoreSessionRenderer
import com.luxmaper.app.camera.UltrawideCameraController
import com.luxmaper.app.model.ArPose2D
import com.luxmaper.app.model.MeasurementPoint
import com.luxmaper.app.model.PlanPose2D
import com.luxmaper.app.model.Point2D
import com.luxmaper.app.model.PositioningEngine
import com.luxmaper.app.model.SampleFloorPlans
import com.luxmaper.app.model.TrackingStatus
import com.luxmaper.app.positioning.CoordinateTransform
import com.luxmaper.app.positioning.FloorPlanCollision
import com.luxmaper.app.positioning.PdrTracker
import com.luxmaper.app.positioning.VisualOdometryTracker
import com.luxmaper.app.ui.PositioningScreen
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class MainActivity : ComponentActivity() {

    private val floorPlan = SampleFloorPlans.userSketchPlan()

    // ARCore
    private var arSession: Session? = null
    private var glSurfaceView: GLSurfaceView? = null
    private var arRenderer: ArCoreSessionRenderer? = null
    private var installRequested = false

    // Камера (тыльный ширик) + Гироскоп (Visual-Inertial Odometry)
    private var pdrTracker: PdrTracker? = null
    private var cameraController: UltrawideCameraController? = null
    private var cameraTextureView: TextureView? = null
    private val voTracker = VisualOdometryTracker()
    private val voRotationBuffer = FloatArray(9)

    private var latestRawHeadingRad: Float = 0f
    private var hasGyroHeading: Boolean = false
    private var headingOffsetRad: Float = 0f

    // Состояние UI
    private var engine by mutableStateOf(PositioningEngine.ARCORE)
    private var hasCameraPermission by mutableStateOf(false)
    private var trackingStatus by mutableStateOf(TrackingStatus.INITIALIZING)
    private var trackingHint by mutableStateOf<String?>("Проверка ARCore...")
    private var latestArPose by mutableStateOf<ArPose2D?>(null)
    private var isDepthSupported by mutableStateOf(false)
    private var centerDepthMeters by mutableStateOf<Float?>(null)

    private var cameraLensLabel by mutableStateOf("Ширик")
    private var trackedFloorPatches by mutableIntStateOf(0)
    private var cameraHeightMeters by mutableFloatStateOf(0.90f)

    private var isStarted by mutableStateOf(false)
    private var coordinateTransform by mutableStateOf<CoordinateTransform?>(null)
    private var currentPlanPose by mutableStateOf<PlanPose2D?>(null)
    private var totalDistanceMeters by mutableFloatStateOf(0f)
    private var wallCollisionEnabled by mutableStateOf(false)

    private val trajectory = mutableStateListOf<Point2D>()
    private val measurementPoints = mutableStateListOf<MeasurementPoint>()

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            setupArSurfaceIfNeeded()
            resumePositioning()
        } else {
            trackingStatus = TrackingStatus.UNAVAILABLE
            trackingHint = "Разрешите камеру для работы визуального позиционирования"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        hasCameraPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (hasCameraPermission) {
            setupArSurfaceIfNeeded()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        setContent {
            MaterialTheme {
                val isReadyToStart = when (engine) {
                    PositioningEngine.ARCORE -> trackingStatus == TrackingStatus.TRACKING && latestArPose != null
                    PositioningEngine.CAMERA_VIO -> trackingStatus == TrackingStatus.TRACKING && hasGyroHeading
                    PositioningEngine.SENSORS_PDR -> trackingStatus == TrackingStatus.TRACKING
                }

                PositioningScreen(
                    floorPlan = floorPlan,
                    engine = engine,
                    arSurfaceView = glSurfaceView,
                    cameraPreviewView = cameraTextureView,
                    cameraLensLabel = cameraLensLabel,
                    trackedFloorPatches = trackedFloorPatches,
                    cameraHeightMeters = cameraHeightMeters,
                    trackingStatus = trackingStatus,
                    trackingHint = trackingHint,
                    isReadyToStart = isReadyToStart,
                    isDepthSupported = isDepthSupported,
                    centerDepthMeters = centerDepthMeters,
                    isStarted = isStarted,
                    currentPlanPose = currentPlanPose,
                    trajectory = trajectory,
                    totalDistanceMeters = totalDistanceMeters,
                    wallCollisionEnabled = wallCollisionEnabled,
                    measurementPoints = measurementPoints,
                    hasCameraPermission = hasCameraPermission,
                    onRequestPermission = {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onStartFromEntrance = { startFromEntrance() },
                    onAddMeasurementPoint = {
                        val pose = currentPlanPose ?: return@PositioningScreen
                        measurementPoints.add(
                            MeasurementPoint(
                                id = measurementPoints.size + 1,
                                position = Point2D(pose.x, pose.y),
                                timestampMs = System.currentTimeMillis()
                            )
                        )
                    },
                    onAdjustCameraHeight = { newHeight ->
                        cameraHeightMeters = newHeight
                        voTracker.cameraHeightMeters = newHeight
                    },
                    onToggleWallCollision = {
                        wallCollisionEnabled = !wallCollisionEnabled
                    },
                    onRestart = {
                        isStarted = false
                        coordinateTransform = null
                        currentPlanPose = null
                        totalDistanceMeters = 0f
                        trajectory.clear()
                        measurementPoints.clear()
                        voTracker.reset()
                    }
                )
            }
        }
    }

    private fun startFromEntrance() {
        val startPt = floorPlan.suggestedStartPoint
        val startHeadingRad = Math.toRadians(floorPlan.suggestedStartHeadingDeg.toDouble()).toFloat()

        when (engine) {
            PositioningEngine.ARCORE -> {
                val arPose = latestArPose ?: return
                val transform = CoordinateTransform.fromOnePointAndHeading(
                    arPose = arPose,
                    planPoint = startPt,
                    planHeadingDeg = floorPlan.suggestedStartHeadingDeg
                )
                coordinateTransform = transform
                isStarted = true
                totalDistanceMeters = 0f
                trajectory.clear()
                measurementPoints.clear()

                val mapped = transform.arToPlan(arPose)
                currentPlanPose = mapped
                trajectory.add(Point2D(mapped.x, mapped.y))
            }

            PositioningEngine.CAMERA_VIO,
            PositioningEngine.SENSORS_PDR -> {
                headingOffsetRad = CoordinateTransform.normalizeAngleRad(
                    startHeadingRad - latestRawHeadingRad
                )
                voTracker.reset()
                isStarted = true
                totalDistanceMeters = 0f
                trajectory.clear()
                measurementPoints.clear()

                currentPlanPose = PlanPose2D(startPt.x, startPt.y, startHeadingRad)
                trajectory.add(startPt)
            }
        }
    }

    private fun setupArSurfaceIfNeeded() {
        if (glSurfaceView != null) return

        val renderer = ArCoreSessionRenderer(this) { update ->
            runOnUiThread {
                if (engine != PositioningEngine.ARCORE) return@runOnUiThread
                trackingStatus = update.status
                trackingHint = update.hintMessage
                isDepthSupported = update.isDepthSupported
                centerDepthMeters = update.centerDepthMeters
                val arPose = update.pose
                if (arPose != null) {
                    latestArPose = arPose
                    val transform = coordinateTransform
                    if (isStarted && transform != null) {
                        val mapped = transform.arToPlan(arPose)
                        currentPlanPose = mapped
                        appendTrajectoryIfMoved(Point2D(mapped.x, mapped.y))
                    }
                }
            }
        }

        val surfaceView = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        arRenderer = renderer
        glSurfaceView = surfaceView
    }

    private fun switchToCameraVio(reasonHint: String) {
        engine = PositioningEngine.CAMERA_VIO
        arSession?.pause()
        arSession?.close()
        arSession = null
        glSurfaceView?.onPause()

        // 1. Запускаем гироскоп (Game Rotation Vector)
        if (pdrTracker == null) {
            pdrTracker = PdrTracker(this) { update ->
                latestRawHeadingRad = update.rawHeadingRad
                hasGyroHeading = true
                if (isStarted && engine == PositioningEngine.CAMERA_VIO) {
                    val planHeading = CoordinateTransform.normalizeAngleRad(
                        update.rawHeadingRad + headingOffsetRad
                    )
                    runOnUiThread {
                        currentPlanPose = currentPlanPose?.copy(headingRad = planHeading)
                    }
                }
            }
        }
        pdrTracker?.start()

        // 2. Запускаем тыльную широкоугольную камеру (Camera2) + оптический поток по полу
        if (cameraTextureView == null) {
            cameraTextureView = TextureView(this)
        }
        voTracker.cameraHeightMeters = cameraHeightMeters
        voTracker.reset()

        if (cameraController == null) {
            cameraController = UltrawideCameraController(
                context = this,
                onCameraSelected = { info ->
                    runOnUiThread {
                        cameraLensLabel = info.label
                        trackingStatus = TrackingStatus.TRACKING
                        trackingHint = reasonHint
                    }
                },
                onLumaFrame = { luma, intrinsics ->
                    val tracker = pdrTracker ?: return@UltrawideCameraController
                    if (!tracker.copyLatestRotationMatrix(voRotationBuffer)) return@UltrawideCameraController

                    val delta = voTracker.processFrame(luma, intrinsics, voRotationBuffer)
                    runOnUiThread {
                        trackedFloorPatches = delta.matchedPatches
                        if (!isStarted || engine != PositioningEngine.CAMERA_VIO) return@runOnUiThread

                        val curr = currentPlanPose ?: return@runOnUiThread
                        val dEast = delta.deltaEastMeters
                        val dNorth = delta.deltaNorthMeters
                        if (dEast == 0f && dNorth == 0f) return@runOnUiThread

                        val cosOff = cos(headingOffsetRad)
                        val sinOff = sin(headingOffsetRad)
                        val planDx = dEast * cosOff + dNorth * sinOff
                        val planDy = dEast * sinOff - dNorth * cosOff

                        val from = Point2D(curr.x, curr.y)
                        val candidate = Point2D(from.x + planDx, from.y + planDy)
                        val resolved = if (wallCollisionEnabled) {
                            FloorPlanCollision.resolveStep(floorPlan, from, candidate)
                        } else {
                            candidate
                        }

                        val planHeading = CoordinateTransform.normalizeAngleRad(
                            latestRawHeadingRad + headingOffsetRad
                        )
                        currentPlanPose = PlanPose2D(resolved.x, resolved.y, planHeading)
                        appendTrajectoryIfMoved(resolved)
                    }
                },
                onError = { err ->
                    runOnUiThread {
                        trackingHint = err
                    }
                }
            )
            cameraTextureView?.let { cameraController?.attachPreview(it) }
        }

        if (hasCameraPermission) {
            cameraController?.start()
            trackingStatus = TrackingStatus.TRACKING
            trackingHint = reasonHint
        }
    }

    private fun appendTrajectoryIfMoved(point: Point2D) {
        val last = trajectory.lastOrNull()
        if (last == null) {
            trajectory.add(point)
            return
        }
        val step = hypot(point.x - last.x, point.y - last.y)
        if (step >= 0.06f) {
            trajectory.add(point)
            totalDistanceMeters += step
        }
    }

    override fun onResume() {
        super.onResume()
        resumePositioning()
    }

    private fun isArCorePackageInstalled(): Boolean = try {
        packageManager.getPackageInfo("com.google.ar.core", 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun resumePositioning() {
        if (!hasCameraPermission) return

        if (engine == PositioningEngine.CAMERA_VIO) {
            pdrTracker?.start()
            cameraController?.start()
            return
        }

        setupArSurfaceIfNeeded()

        try {
            if (arSession == null) {
                if (!isArCorePackageInstalled()) {
                    val availability = ArCoreApk.getInstance().checkAvailability(this)
                    if (availability.isUnsupported) {
                        switchToCameraVio("Тыльный ширик + гироскоп (визуальная одометрия по полу)")
                        return
                    }
                    when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                        ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                            installRequested = true
                            return
                        }
                        ArCoreApk.InstallStatus.INSTALLED -> Unit
                    }
                }

                val session = Session(this)
                arRenderer?.configureSession(session)
                arRenderer?.attachSession(session)
                arSession = session
            }

            arSession?.resume()
            glSurfaceView?.onResume()
        } catch (_: UnavailableException) {
            switchToCameraVio("Тыльный ширик + гироскоп (визуальная одометрия по полу)")
        } catch (_: Exception) {
            switchToCameraVio("Тыльный ширик + гироскоп (визуальная одометрия по полу)")
        }
    }

    override fun onPause() {
        super.onPause()
        cameraController?.stop()
        pdrTracker?.stop()
        glSurfaceView?.onPause()
        arSession?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraController?.stop()
        pdrTracker?.stop()
        arRenderer?.detachSession()
        arSession?.close()
        arSession = null
    }
}
