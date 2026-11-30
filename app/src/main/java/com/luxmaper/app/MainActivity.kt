package com.luxmaper.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.IBinder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import androidx.lifecycle.Lifecycle
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import com.luxmaper.app.ar.ArCoreSessionRenderer
import com.luxmaper.app.camera.HeldLuxMeter
import com.luxmaper.app.camera.LuxEstimator
import com.luxmaper.app.camera.UltrawideCameraController
import com.luxmaper.app.feedback.ScanFeedback
import com.luxmaper.app.link.LeadLuxClient
import com.luxmaper.app.link.LuxLink
import com.luxmaper.app.link.LuxMeterService
import com.luxmaper.app.link.NearbyPhone
import com.luxmaper.app.link.bluetoothAdapter
import com.luxmaper.app.model.ArPose2D
import com.luxmaper.app.model.MeasurementPoint
import com.luxmaper.app.model.PlanPose2D
import com.luxmaper.app.model.Point2D
import com.luxmaper.app.model.PositioningEngine
import com.luxmaper.app.model.SampleFloorPlans
import com.luxmaper.app.model.TrackingStatus
import com.luxmaper.app.positioning.AttitudeSample
import com.luxmaper.app.positioning.CoordinateTransform
import com.luxmaper.app.positioning.DoorAnchoring
import com.luxmaper.app.positioning.FloorPlanCollision
import com.luxmaper.app.positioning.PdrTracker
import com.luxmaper.app.positioning.PhoneAttitude
import com.luxmaper.app.positioning.VisualOdometryTracker
import com.luxmaper.app.session.SessionLogger
import com.luxmaper.app.ui.LuxMeterScreen
import com.luxmaper.app.ui.PositioningScreen
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

class MainActivity : ComponentActivity() {

    private val floorPlan = SampleFloorPlans.officePlan()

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
    private var infoBanner by mutableStateOf<String?>(null)
    private var latestArPose: ArPose2D? = null
    private var startArPose: ArPose2D? = null
    private val arTrajectory = mutableListOf<ArPose2D>()
    private var lastValidArPose: ArPose2D? = null
    private var lastValidArTimeMs: Long = 0L
    private var consecutiveDivergedFrames: Int = 0
    private var pendingReanchorPlanPose: PlanPose2D? = null
    private val doorAnchoring = DoorAnchoring(floorPlan)

    @Volatile
    private var sessionLogger: SessionLogger? = null

    private var cameraResumeAttempts = 0

    private enum class LuxPhase { IDLE, CAPTURE, WAIT_WALKING }

    private enum class PhoneRole { LEAD, LUX }

    private enum class BluetoothGoal { LEAD, LUX }

    private val luxHandler = Handler(Looper.getMainLooper())
    private val scanFeedback by lazy { ScanFeedback(this) }
    private val phoneAttitude by lazy {
        PhoneAttitude(this) { sample -> runOnUiThread { onPhoneAttitude(sample) } }
    }
    private var luxPhase = LuxPhase.IDLE
    private var ceilingSinceMs = 0L
    private var walkingSinceMs = 0L
    private val luxSamples = ArrayList<Float>(10)
    private var lastLuxSampleAtMs = 0L
    private var announceArReady = false
    private var latestCameraUp = 0f
    private var latestGyroRadPerSec = 0f
    private var latestGyroHeadingRad = 0f
    private var hasGyroAttitude = false
    private var gyroToPlanOffsetRad: Float? = null
    private var pausedPlanPoint: Point2D? = null
    private var pausedGyroOffsetRad: Float? = null
    private var pendingLuxResumePoint: Point2D? = null
    private var pendingLuxResumeGyroOffsetRad: Float? = null

    @Volatile
    private var latestLuxEstimate: Float? = null

    @Volatile
    private var latestLuxAtMs = 0L
    private var hasArPose by mutableStateOf(false)
    private var arScaleFactor by mutableFloatStateOf(1f)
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
    private var gridModeEnabled by mutableStateOf(false)

    private val trajectory = mutableStateListOf<Point2D>()
    private val measurementPoints = mutableStateListOf<MeasurementPoint>()

    private var phoneRole by mutableStateOf(PhoneRole.LEAD)
    private var remoteLuxEnabled by mutableStateOf(false)
    private var linkStatus by mutableStateOf("")
    private var nearbyPhones by mutableStateOf<List<NearbyPhone>>(emptyList())
    private var luxReadout by mutableStateOf("—")
    private var luxAimHint by mutableStateOf(HeldLuxMeter.AIM_DOWN_HINT)
    private var bluetoothGoal: BluetoothGoal? = null
    private var leadClient: LeadLuxClient? = null
    private var luxService: LuxMeterService? = null
    private var luxServiceBound = false

    private val luxServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = (service as? LuxMeterService.LocalBinder)?.service ?: return
            luxService = bound
            bound.setUiListener { state ->
                luxReadout = state.luxText
                luxAimHint = state.aimHint
                linkStatus = state.linkStatus
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            luxService = null
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            setupArSurfaceIfNeeded()
            if (bluetoothGoal == BluetoothGoal.LUX) {
                retryBluetoothGoal()
            } else {
                resumePositioning()
            }
        } else {
            trackingStatus = TrackingStatus.UNAVAILABLE
            trackingHint = "Разрешите камеру для работы визуального позиционирования"
        }
    }

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val bluetoothGranted = requiredBluetoothPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        if (bluetoothGranted) {
            retryBluetoothGoal()
        } else {
            bluetoothGoal = null
            linkStatus = "Нужен доступ к Bluetooth"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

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
                if (phoneRole == PhoneRole.LUX) {
                    LuxMeterScreen(
                        luxText = luxReadout,
                        aimHint = luxAimHint,
                        linkStatus = linkStatus,
                        onShowPhone = { requestDiscoverable() },
                        onBack = { exitLuxMeter() }
                    )
                    return@MaterialTheme
                }

                val isReadyToStart = when (engine) {
                    PositioningEngine.ARCORE -> trackingStatus == TrackingStatus.TRACKING && hasArPose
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
                    trackingHint = trackingHint ?: infoBanner,
                    isReadyToStart = isReadyToStart,
                    isDepthSupported = isDepthSupported,
                    centerDepthMeters = centerDepthMeters,
                    arScaleFactor = arScaleFactor,
                    isStarted = isStarted,
                    currentPlanPose = currentPlanPose,
                    trajectory = trajectory,
                    totalDistanceMeters = totalDistanceMeters,
                    wallCollisionEnabled = wallCollisionEnabled,
                    measurementPoints = measurementPoints,
                    gridModeEnabled = gridModeEnabled,
                    onToggleGridMode = { gridModeEnabled = !gridModeEnabled },
                    hasCameraPermission = hasCameraPermission,
                    onRequestPermission = {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onStartFromEntrance = { startFromEntrance() },
                    onCalibrateCorridorEnd = { calibrateAtCorridorEnd() },
                    onAdjustCameraHeight = { newHeight ->
                        cameraHeightMeters = newHeight
                        voTracker.cameraHeightMeters = newHeight
                    },
                    onToggleWallCollision = {
                        wallCollisionEnabled = !wallCollisionEnabled
                    },
                    onRestart = {
                        cancelLuxCapture(resumeAr = true)
                        closeSessionLog("restart")
                        isStarted = false
                        coordinateTransform = null
                        currentPlanPose = null
                        startArPose = null
                        arTrajectory.clear()
                        infoBanner = null
                        pendingReanchorPlanPose = null
                        gyroToPlanOffsetRad = null
                        pausedPlanPoint = null
                        pausedGyroOffsetRad = null
                        pendingLuxResumePoint = null
                        pendingLuxResumeGyroOffsetRad = null
                        lastValidArPose = null
                        lastValidArTimeMs = 0L
                        consecutiveDivergedFrames = 0
                        arScaleFactor = 1f
                        totalDistanceMeters = 0f
                        trajectory.clear()
                        measurementPoints.clear()
                        voTracker.reset()
                    },
                    remoteLuxEnabled = remoteLuxEnabled,
                    linkStatus = linkStatus,
                    nearbyPhones = nearbyPhones,
                    onToggleRemoteLux = { toggleRemoteLux() },
                    onOpenLuxMeter = { openLuxMeter() },
                    onPickPhone = { address -> leadClient?.connect(address) }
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
                startArPose = arPose
                arTrajectory.clear()
                arTrajectory.add(arPose)
                infoBanner = if (floorPlan.id == "office_v1") {
                    "Прижмите телефон к стене напротив входа и нажмите «Конец кор.»"
                } else {
                    "Пройдите к концу коридора и нажмите «Конец кор.»"
                }
                arScaleFactor = 1f
                val transform = CoordinateTransform.fromOnePointAndHeading(
                    arPose = arPose,
                    planPoint = startPt,
                    planHeadingDeg = floorPlan.suggestedStartHeadingDeg,
                    scale = 1f
                )
                coordinateTransform = transform
                isStarted = true
                totalDistanceMeters = 0f
                trajectory.clear()
                measurementPoints.clear()

                val mapped = transform.arToPlan(arPose)
                currentPlanPose = mapped
                trajectory.add(Point2D(mapped.x, mapped.y))
                doorAnchoring.reset()
                gyroToPlanOffsetRad = null
                pausedPlanPoint = null
                pausedGyroOffsetRad = null
                pendingLuxResumePoint = null
                pendingLuxResumeGyroOffsetRad = null
                phoneAttitude.start()

                closeSessionLog("new_start")
                sessionLogger = SessionLogger.start(this, floorPlan)?.also { logger ->
                    logger.logEvent("START", "heading_deg=${floorPlan.suggestedStartHeadingDeg}", startPt)
                    logger.logTransform("start", transform)
                }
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

    private fun selectEngine(target: PositioningEngine) {
        if (engine == target) return
        // Сбрасываем текущий обход при смене движка
        closeSessionLog("engine_change")
        isStarted = false
        coordinateTransform = null
        currentPlanPose = null
        startArPose = null
        pendingReanchorPlanPose = null
        lastValidArPose = null
        lastValidArTimeMs = 0L
        consecutiveDivergedFrames = 0
        arScaleFactor = 1f
        totalDistanceMeters = 0f
        trajectory.clear()
        measurementPoints.clear()
        voTracker.reset()

        // Останавливаем предыдущие источники
        cameraController?.stop()
        if (target != PositioningEngine.ARCORE) {
            glSurfaceView?.onPause()
            arSession?.pause()
        }

        when (target) {
            PositioningEngine.ARCORE -> {
                pdrTracker?.stop()
                engine = PositioningEngine.ARCORE
                trackingStatus = TrackingStatus.INITIALIZING
                trackingHint = "Запуск ARCore..."
                resumePositioning()
            }

            PositioningEngine.SENSORS_PDR -> {
                engine = PositioningEngine.SENSORS_PDR
                ensurePdrTrackerStarted()
                trackingStatus = TrackingStatus.TRACKING
                trackingHint = "Шагомер + гироскоп (работает даже в темноте)"
            }

            PositioningEngine.CAMERA_VIO -> {
                switchToCameraVio("Тыльный ширик + гироскоп")
            }
        }
    }

    private fun ensurePdrTrackerStarted() {
        if (pdrTracker == null) {
            pdrTracker = PdrTracker(this) { update ->
                latestRawHeadingRad = update.rawHeadingRad
                hasGyroHeading = true
                if (!isStarted) return@PdrTracker
                val planHeading = CoordinateTransform.normalizeAngleRad(
                    update.rawHeadingRad + headingOffsetRad
                )
                runOnUiThread {
                    val curr = currentPlanPose ?: return@runOnUiThread
                    if (engine == PositioningEngine.SENSORS_PDR && update.stepDetected) {
                        val stepLen = update.stepLengthMeters
                        val from = Point2D(curr.x, curr.y)
                        val candidate = Point2D(
                            x = from.x + sin(planHeading) * stepLen,
                            y = from.y - cos(planHeading) * stepLen
                        )
                        val resolved = if (wallCollisionEnabled) {
                            FloorPlanCollision.resolveStep(floorPlan, from, candidate)
                        } else {
                            candidate
                        }
                        currentPlanPose = PlanPose2D(resolved.x, resolved.y, planHeading)
                        appendTrajectoryIfMoved(resolved)
                    } else if (engine == PositioningEngine.SENSORS_PDR || engine == PositioningEngine.CAMERA_VIO) {
                        currentPlanPose = curr.copy(headingRad = planHeading)
                    }
                }
            }
        }
        pdrTracker?.start()
    }

    /**
     * Калибровка масштаба и поворота по известной точке в конце коридора (`FloorPlan.alignmentPoint`).
     */
    private fun calibrateAtCorridorEnd() {
        if (!isStarted) return
        val planP1 = floorPlan.suggestedStartPoint
        val planP2 = floorPlan.alignmentPoint ?: return

        if (engine == PositioningEngine.SENSORS_PDR) {
            val curr = currentPlanPose ?: return
            val walkedDist = hypot(curr.x - planP1.x, curr.y - planP1.y)
            val realDist = hypot(planP2.x - planP1.x, planP2.y - planP1.y)
            if (walkedDist >= 0.5f) {
                val tracker = pdrTracker
                if (tracker != null) {
                    val newStep = (tracker.baseStepLengthMeters * (realDist / walkedDist)).coerceIn(0.45f, 1.05f)
                    tracker.baseStepLengthMeters = newStep
                    arScaleFactor = newStep
                    trackingHint = String.format(java.util.Locale.US, "Длина шага откалибрована: %.0f см", newStep * 100f)
                }
            }
            currentPlanPose = curr.copy(x = planP2.x, y = planP2.y)
            trajectory.clear()
            trajectory.add(planP1)
            trajectory.add(planP2)
            totalDistanceMeters = realDist
            return
        }

        if (engine != PositioningEngine.ARCORE) return
        val p1 = startArPose ?: return
        val p2 = latestArPose ?: return

        // Чистое выравнивание угла по коридору (масштаб ARCore 1:1 уже точный!)
        val result = CoordinateTransform.fromTwoPoints(
            arPoint1 = p1,
            arPoint2 = p2,
            planPoint1 = planP1,
            planPoint2 = planP2
        ) ?: return

        val (calibrated, distDiffMeters) = result
        val oldRot = coordinateTransform?.rotationRad ?: calibrated.rotationRad
        val deltaDeg = Math.toDegrees(
            CoordinateTransform.normalizeAngleRad(calibrated.rotationRad - oldRot).toDouble()
        )

        // Дальше ведём трек от точки «Конец кор.»: расхождение длины отрезка не уходит дальше по маршруту
        val snapped = calibrated.copy(
            arOriginX = p2.x,
            arOriginZ = p2.z,
            planOriginX = planP2.x,
            planOriginY = planP2.y
        )
        coordinateTransform = snapped
        arScaleFactor = 1f

        // Перерисовываем пройденный трек (от старта) с выровненным углом
        trajectory.clear()
        var dist = 0f
        var prevPlan: Point2D? = null
        arTrajectory.forEach { raw ->
            val m = calibrated.arToPlan(raw)
            val pt = Point2D(m.x, m.y)
            if (prevPlan == null) {
                trajectory.add(pt)
                prevPlan = pt
            } else {
                val step = hypot(pt.x - prevPlan!!.x, pt.y - prevPlan!!.y)
                if (step >= 0.06f) {
                    trajectory.add(pt)
                    dist += step
                    prevPlan = pt
                }
            }
        }
        val mapped = snapped.arToPlan(p2)
        currentPlanPose = mapped
        trajectory.add(Point2D(mapped.x, mapped.y))
        totalDistanceMeters = dist

        // Пересчитываем уже поставленные точки (например, точку 1) в выровненной системе координат
        for (i in measurementPoints.indices) {
            val mp = measurementPoints[i]
            val raw = mp.rawArPose ?: continue
            val newPos = calibrated.arToPlan(raw)
            val newPt = Point2D(newPos.x, newPos.y)
            val cp = mp.targetCheckpointId?.let { id -> floorPlan.testCheckpoints.firstOrNull { it.id == id } }
            val newErr = cp?.let { hypot(newPt.x - it.position.x, newPt.y - it.position.y) }
            measurementPoints[i] = mp.copy(position = newPt, errorMeters = newErr)
        }

        doorAnchoring.reset()
        gyroToPlanOffsetRad = null

        infoBanner = String.format(
            java.util.Locale.US,
            "Ось выровнена (%+.1f°), длина %+.0f см",
            deltaDeg,
            distDiffMeters * 100f
        )
        sessionLogger?.apply {
            logEvent(
                "ALIGN",
                String.format(
                    java.util.Locale.US,
                    "delta_deg=%.2f;ar_len_minus_plan_cm=%.1f;plan_len_m=%.3f",
                    deltaDeg,
                    distDiffMeters * 100f,
                    hypot(planP2.x - planP1.x, planP2.y - planP1.y)
                ),
                planP2
            )
            logTransform("align", snapped)
        }
    }

    private fun closeSessionLog(reason: String) {
        sessionLogger?.let { logger ->
            logger.logEvent("END", "reason=$reason")
            logger.close()
        }
        sessionLogger = null
    }

    private fun reanchorAt(arPose: ArPose2D, planPose: PlanPose2D, reason: String) {
        val transform = CoordinateTransform.fromOnePointAndHeading(
            arPose = arPose,
            planPoint = Point2D(planPose.x, planPose.y),
            planHeadingDeg = Math.toDegrees(planPose.headingRad.toDouble()).toFloat(),
            scale = arScaleFactor
        )
        coordinateTransform = transform
        doorAnchoring.reset()
        sessionLogger?.apply {
            logEvent(reason, "", Point2D(planPose.x, planPose.y))
            logTransform(reason.lowercase(), transform)
        }
    }

    private fun setupArSurfaceIfNeeded() {
        if (glSurfaceView != null) return

        val renderer = ArCoreSessionRenderer(this) { update ->
            runOnUiThread {
                if (engine != PositioningEngine.ARCORE) return@runOnUiThread
                if (isDepthSupported != update.isDepthSupported) isDepthSupported = update.isDepthSupported
                if (centerDepthMeters != update.centerDepthMeters) centerDepthMeters = update.centerDepthMeters

                val arPose = update.pose
                if (arPose == null) {
                    if (trackingStatus != update.status) trackingStatus = update.status
                    if (trackingHint != update.hintMessage) trackingHint = update.hintMessage
                    return@runOnUiThread
                }

                // Защита от «разлёта» VIO (NaN / сотни метров)
                val now = System.currentTimeMillis()
                val isFiniteAndBounded = arPose.x.isFinite() &&
                    arPose.z.isFinite() &&
                    arPose.headingRad.isFinite() &&
                    abs(arPose.x) < 500f &&
                    abs(arPose.z) < 500f

                if (!isFiniteAndBounded) {
                    consecutiveDivergedFrames++
                    if (consecutiveDivergedFrames >= 3) {
                        handleArDivergence("Сбой ARCore (разлёт координат) — перезапуск...")
                    }
                    return@runOnUiThread
                }

                // Мягкий фильтр одиночных выбросов без перезапуска сессии ARCore (под плавный шаг ≤ 3 км/ч)
                val prevAr = lastValidArPose
                if (prevAr != null && lastValidArTimeMs > 0L) {
                    val dtSec = ((now - lastValidArTimeMs).coerceIn(16L, 3000L)) / 1000f
                    val stepMeters = hypot(arPose.x - prevAr.x, arPose.z - prevAr.z)
                    val maxAllowedStep = max(0.25f, dtSec * 2.0f)
                    if (stepMeters > maxAllowedStep) {
                        // Если ARCore после паузы перепрыгнул в другую точку — перепривязываемся, не убивая сессию
                        if (isStarted && currentPlanPose != null) {
                            val gyroHdg = currentGyroPlanHeading() ?: currentPlanPose!!.headingRad
                            reanchorAt(arPose, currentPlanPose!!.copy(headingRad = gyroHdg), "OUTLIER_JUMP")
                        }
                        lastValidArPose = arPose
                        lastValidArTimeMs = now
                        latestArPose = arPose
                        return@runOnUiThread
                    }
                }

                consecutiveDivergedFrames = 0
                lastValidArPose = arPose
                lastValidArTimeMs = now
                latestArPose = arPose
                if (!hasArPose) hasArPose = true
                if (trackingStatus != update.status) trackingStatus = update.status

                // Возврат в новую AR-сессию после замера люкса: привязываем к точке замера и углу от гироскопа
                val luxResumePoint = pendingLuxResumePoint
                if (isStarted && luxResumePoint != null) {
                    val expectedHeading = if (hasGyroAttitude && pendingLuxResumeGyroOffsetRad != null) {
                        CoordinateTransform.normalizeAngleRad(
                            latestGyroHeadingRad + pendingLuxResumeGyroOffsetRad!!
                        )
                    } else {
                        currentPlanPose?.headingRad ?: 0f
                    }
                    reanchorAt(
                        arPose = arPose,
                        planPose = PlanPose2D(luxResumePoint.x, luxResumePoint.y, expectedHeading),
                        reason = "LUX_RESUME"
                    )
                    pendingLuxResumePoint = null
                    pendingLuxResumeGyroOffsetRad = null
                    startArPose = null
                }

                if (announceArReady && update.status == TrackingStatus.TRACKING) {
                    announceArReady = false
                    scanFeedback.playReady()
                    trackingHint = null
                } else if (trackingHint != update.hintMessage) {
                    trackingHint = update.hintMessage
                }

                // Если был авто-перезапуск ARCore во время обхода — бесшовно привязываемся к последней хорошей точке
                val reanchor = pendingReanchorPlanPose
                if (isStarted && reanchor != null) {
                    val gyroHdg = currentGyroPlanHeading() ?: reanchor.headingRad
                    reanchorAt(arPose, reanchor.copy(headingRad = gyroHdg), "REANCHOR")
                    pendingReanchorPlanPose = null
                    trackingHint = null
                }

                var transform = coordinateTransform
                if (isStarted && transform != null) {
                    doorAnchoring.update(transform, arPose, now)?.let { corr ->
                        transform = corr.transform
                        coordinateTransform = corr.transform
                        infoBanner = String.format(
                            java.util.Locale.US,
                            "Проём %s м: поправка %.0f см",
                            corr.door.label,
                            corr.shiftMeters * 100f
                        )
                        sessionLogger?.apply {
                            logEvent(
                                "DOOR_SNAP",
                                String.format(
                                    java.util.Locale.US,
                                    "door=%s;est_x=%.3f;est_y=%.3f;shift_cm=%.1f",
                                    corr.door.label,
                                    corr.estimated.x,
                                    corr.estimated.y,
                                    corr.shiftMeters * 100f
                                ),
                                corr.corrected
                            )
                            logTransform("door", corr.transform)
                        }
                    }
                    val mapped = transform!!.arToPlan(arPose)
                    currentPlanPose = mapped
                    // Синхронизируем гироскоп с планом только при спокойном телефоне в положении обхода,
                    // иначе латентность между кадром ARCore и гироскопом при взмахе рукой даёт сдвиг 15–25°
                    if (luxPhase == LuxPhase.IDLE &&
                        hasGyroAttitude &&
                        latestCameraUp < 0.20f &&
                        latestGyroRadPerSec < 0.25f
                    ) {
                        val measured = CoordinateTransform.normalizeAngleRad(
                            mapped.headingRad - latestGyroHeadingRad
                        )
                        val prev = gyroToPlanOffsetRad
                        gyroToPlanOffsetRad = if (prev == null) {
                            measured
                        } else {
                            val diff = CoordinateTransform.normalizeAngleRad(measured - prev)
                            CoordinateTransform.normalizeAngleRad(prev + diff * 0.08f)
                        }
                    }
                    sessionLogger?.logPose(arPose, mapped)
                    val lastRaw = arTrajectory.lastOrNull()
                    if (lastRaw == null || hypot(arPose.x - lastRaw.x, arPose.z - lastRaw.z) >= 0.06f) {
                        arTrajectory.add(arPose)
                    }
                    appendTrajectoryIfMoved(Point2D(mapped.x, mapped.y))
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

        renderer.rawFrameListener = { frame -> sessionLogger?.logFrame(frame) }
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
        ensurePdrTrackerStarted()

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

    private fun handleArDivergence(reason: String) {
        consecutiveDivergedFrames = 0
        lastValidArPose = null
        lastValidArTimeMs = 0L
        if (isStarted && currentPlanPose != null) {
            pendingReanchorPlanPose = currentPlanPose
        }
        trackingStatus = TrackingStatus.INITIALIZING
        trackingHint = reason
        sessionLogger?.logEvent("DIVERGENCE", "reason=$reason")

        try {
            // Сначала ставим GLSurfaceView на паузу, чтобы не было гонки с GL-потоком и чёрного экрана
            glSurfaceView?.onPause()
            arRenderer?.detachSession()
            arSession?.pause()
            arSession?.close()
            arSession = null

            val newSession = Session(this)
            arRenderer?.configureSession(newSession)
            arRenderer?.attachSession(newSession)
            newSession.resume()
            arSession = newSession
            glSurfaceView?.onResume()
        } catch (e: Exception) {
            trackingHint = "Не удалось перезапустить ARCore: ${e.message}"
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

    private fun currentGyroPlanHeading(): Float? {
        val offset = gyroToPlanOffsetRad ?: return null
        if (!hasGyroAttitude) return null
        return CoordinateTransform.normalizeAngleRad(latestGyroHeadingRad + offset)
    }

    private fun onPhoneAttitude(sample: AttitudeSample) {
        latestCameraUp = sample.cameraUp
        latestGyroRadPerSec = sample.gyroRadPerSec
        latestGyroHeadingRad = sample.headingRad
        hasGyroAttitude = true

        if (!isStarted || engine != PositioningEngine.ARCORE) return
        if (phoneRole == PhoneRole.LUX || remoteLuxEnabled) {
            ceilingSinceMs = 0L
            walkingSinceMs = 0L
            return
        }

        val ceiling = sample.cameraUp > PhoneAttitude.UP_ENTER &&
            sample.gyroRadPerSec < PhoneAttitude.STILL_GYRO
        if (luxPhase == LuxPhase.IDLE && ceiling && trackingStatus == TrackingStatus.TRACKING && currentPlanPose != null) {
            if (ceilingSinceMs == 0L) ceilingSinceMs = sample.timeMs
            if (sample.timeMs - ceilingSinceMs >= PhoneAttitude.STABLE_MS) {
                ceilingSinceMs = 0L
                beginLuxCapture()
            }
        } else if (!ceiling) {
            ceilingSinceMs = 0L
        }

        val walking = sample.cameraUp < PhoneAttitude.UP_EXIT &&
            sample.gyroRadPerSec < 0.8f
        if (luxPhase == LuxPhase.WAIT_WALKING && walking) {
            if (walkingSinceMs == 0L) walkingSinceMs = sample.timeMs
            if (sample.timeMs - walkingSinceMs >= PhoneAttitude.WALK_HOLD_MS) {
                walkingSinceMs = 0L
                resumeArAfterLux()
            }
        } else if (!walking) {
            walkingSinceMs = 0L
        }
    }

    private fun beginLuxCapture() {
        val pose = currentPlanPose
        if (luxPhase != LuxPhase.IDLE || pose == null) return
        luxPhase = LuxPhase.CAPTURE
        pausedPlanPoint = Point2D(pose.x, pose.y)
        pausedGyroOffsetRad = gyroToPlanOffsetRad
        luxSamples.clear()
        lastLuxSampleAtMs = 0L
        latestLuxEstimate = null
        latestLuxAtMs = 0L
        trackingStatus = TrackingStatus.PAUSED
        trackingHint = "Ширик вверх: пауза AR"
        sessionLogger?.logEvent(
            "LUX_PAUSE",
            "",
            pausedPlanPoint
        )

        glSurfaceView?.onPause()
        arRenderer?.detachSession()
        try {
            arSession?.pause()
        } catch (_: Throwable) {
        }
        try {
            arSession?.close()
        } catch (_: Throwable) {
        }
        arSession = null
        lastValidArPose = null
        lastValidArTimeMs = 0L
        openLuxCamera()

        luxHandler.postDelayed({
            if (luxPhase != LuxPhase.CAPTURE) return@postDelayed
            scanFeedback.play(1)
            trackingHint = "Замер освещённости"
            repeat(10) { index ->
                luxHandler.postDelayed({ takeLuxSample() }, index * 200L)
            }
            luxHandler.postDelayed({ finishLuxCapture() }, 2000L)
        }, 1000L)
    }

    private fun openLuxCamera() {
        cameraController?.stop()
        val controller = UltrawideCameraController(
            context = this,
            onCameraSelected = { info ->
                runOnUiThread { cameraLensLabel = info.label }
            },
            onLumaFrame = { _, _ -> },
            onError = { err ->
                runOnUiThread {
                    if (luxPhase == LuxPhase.CAPTURE) trackingHint = err
                }
            },
            onBrightness = { mean, exposureNs, iso ->
                val lux = LuxEstimator.estimate(mean, exposureNs, iso) ?: return@UltrawideCameraController
                latestLuxEstimate = lux
                latestLuxAtMs = SystemClock.elapsedRealtime()
            }
        )
        cameraController = controller
        if (hasCameraPermission) controller.start()
    }

    private fun takeLuxSample() {
        if (luxPhase != LuxPhase.CAPTURE) return
        val at = latestLuxAtMs
        val lux = latestLuxEstimate
        if (lux == null || at <= lastLuxSampleAtMs) return
        lastLuxSampleAtMs = at
        luxSamples.add(lux)
    }

    private fun finishLuxCapture() {
        if (luxPhase != LuxPhase.CAPTURE) return
        scanFeedback.play(2)
        val pose = currentPlanPose
        val avg = LuxEstimator.average(luxSamples)
        if (avg != null && pose != null) {
            val point = Point2D(pose.x, pose.y)
            measurementPoints.add(
                MeasurementPoint(
                    id = measurementPoints.size + 1,
                    position = point,
                    timestampMs = System.currentTimeMillis(),
                    lux = avg,
                    rawArPose = latestArPose
                )
            )
            infoBanner = "Замер: ${avg.toInt()} лк"
            sessionLogger?.logEvent(
                "LUX",
                String.format(
                    java.util.Locale.US,
                    "lux=%.1f;n=%d",
                    avg,
                    luxSamples.size
                ),
                point
            )
        } else {
            infoBanner = "Замер не получился"
            sessionLogger?.logEvent("LUX", "lux=none;n=${luxSamples.size}")
        }
        trackingHint = "Верните телефон перед собой"
        luxPhase = LuxPhase.WAIT_WALKING
        walkingSinceMs = 0L
        cameraController?.stop()
        cameraController = null
    }

    private fun resumeArAfterLux() {
        if (luxPhase != LuxPhase.WAIT_WALKING) return
        luxPhase = LuxPhase.IDLE
        cameraResumeAttempts = 0
        pendingLuxResumePoint = pausedPlanPoint
        pendingLuxResumeGyroOffsetRad = pausedGyroOffsetRad
        pausedPlanPoint = null
        pausedGyroOffsetRad = null
        lastValidArPose = null
        lastValidArTimeMs = 0L
        announceArReady = true
        scanFeedback.startArWaiting()
        trackingStatus = TrackingStatus.INITIALIZING
        trackingHint = "ARCore запускается"
        resumePositioning()
    }

    private fun cancelLuxCapture(resumeAr: Boolean) {
        luxHandler.removeCallbacksAndMessages(null)
        scanFeedback.stopArWaiting()
        val busy = luxPhase != LuxPhase.IDLE
        luxPhase = LuxPhase.IDLE
        cameraResumeAttempts = 0
        announceArReady = false
        ceilingSinceMs = 0L
        walkingSinceMs = 0L
        latestLuxEstimate = null
        pausedPlanPoint = null
        pausedGyroOffsetRad = null
        pendingLuxResumePoint = null
        pendingLuxResumeGyroOffsetRad = null
        if (!busy) return
        cameraController?.stop()
        cameraController = null
        if (resumeAr && engine == PositioningEngine.ARCORE) {
            trackingHint = null
            resumePositioning()
        }
    }

    override fun onResume() {
        super.onResume()
        cameraResumeAttempts = 0
        retryBluetoothGoal()
        if (phoneRole == PhoneRole.LUX) return
        if (isStarted && engine == PositioningEngine.ARCORE) {
            phoneAttitude.start()
        }
        if (luxPhase != LuxPhase.IDLE) return
        resumePositioning()
    }

    private fun scheduleCameraResumeRetry() {
        if (cameraResumeAttempts >= 3) {
            scanFeedback.stopArWaiting()
            trackingStatus = TrackingStatus.UNAVAILABLE
            trackingHint = "Камера недоступна"
            return
        }
        cameraResumeAttempts++
        trackingStatus = TrackingStatus.INITIALIZING
        trackingHint = "Камера ещё занята, повтор ARCore..."
        window.decorView.postDelayed({
            if (!isFinishing && !isDestroyed &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) {
                resumePositioning()
            }
        }, 400L)
    }

    private fun resumePositioning() {
        if (phoneRole == PhoneRole.LUX) return
        if (engine == PositioningEngine.SENSORS_PDR) {
            ensurePdrTrackerStarted()
            return
        }

        if (!hasCameraPermission) return

        if (engine == PositioningEngine.CAMERA_VIO) {
            ensurePdrTrackerStarted()
            cameraController?.start()
            return
        }

        setupArSurfaceIfNeeded()

        try {
            if (arSession == null) {
                val availability = ArCoreApk.getInstance().checkAvailability(this)
                if (availability.isUnsupported) {
                    switchToCameraVio("ARCore не поддерживается — включён тыльный ширик + гироскоп")
                    return
                }

                when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                        installRequested = true
                        trackingStatus = TrackingStatus.INITIALIZING
                        trackingHint = "Установите или обновите «Сервисы Google Play для AR»..."
                        return
                    }
                    ArCoreApk.InstallStatus.INSTALLED -> Unit
                }

                val session = Session(this)
                arRenderer?.configureSession(session)
                arRenderer?.attachSession(session)
                arSession = session
            }

            arSession?.resume()
            glSurfaceView?.onResume()
        } catch (_: CameraNotAvailableException) {
            scheduleCameraResumeRetry()
        } catch (_: UnavailableDeviceNotCompatibleException) {
            switchToCameraVio("ARCore не поддерживается — включён тыльный ширик + гироскоп")
        } catch (_: UnavailableArcoreNotInstalledException) {
            trackingStatus = TrackingStatus.UNAVAILABLE
            trackingHint = "Установите «Сервисы Google Play для AR» в Google Play"
        } catch (_: UnavailableApkTooOldException) {
            trackingStatus = TrackingStatus.UNAVAILABLE
            trackingHint = "Обновите «Сервисы Google Play для AR» в Google Play"
        } catch (_: UnavailableUserDeclinedInstallationException) {
            trackingStatus = TrackingStatus.UNAVAILABLE
            trackingHint = "Нужно установить/обновить «Сервисы Google Play для AR»"
        } catch (_: UnavailableSdkTooOldException) {
            trackingStatus = TrackingStatus.UNAVAILABLE
            trackingHint = "Требуется обновить ARCore SDK в приложении"
        } catch (e: Exception) {
            scanFeedback.stopArWaiting()
            trackingStatus = TrackingStatus.UNAVAILABLE
            trackingHint = "Ошибка ARCore: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    override fun onPause() {
        super.onPause()
        luxHandler.removeCallbacksAndMessages(null)
        scanFeedback.stopArWaiting()
        if (luxPhase == LuxPhase.CAPTURE) {
            luxPhase = LuxPhase.WAIT_WALKING
            trackingHint = "Верните телефон перед собой"
        }
        phoneAttitude.stop()
        cameraController?.stop()
        pdrTracker?.stop()
        glSurfaceView?.onPause()
        arSession?.pause()
        sessionLogger?.apply {
            logEvent("APP_PAUSE")
            flush()
        }
    }

    override fun onDestroy() {
        stopLeadLink()
        stopLuxMeterService()
        super.onDestroy()
        luxHandler.removeCallbacksAndMessages(null)
        phoneAttitude.stop()
        scanFeedback.release()
        closeSessionLog("destroy")
        cameraController?.stop()
        pdrTracker?.stop()
        arRenderer?.detachSession()
        arSession?.close()
        arSession = null
    }

    private fun toggleRemoteLux() {
        if (remoteLuxEnabled) {
            stopLeadLink()
            linkStatus = ""
            return
        }
        ensureBluetooth(BluetoothGoal.LEAD) { startLeadLink() }
    }

    private fun openLuxMeter() {
        ensureBluetooth(BluetoothGoal.LUX) { openLuxMeterNow() }
    }

    private fun ensureBluetooth(goal: BluetoothGoal, ready: () -> Unit) {
        bluetoothGoal = goal
        val adapter = bluetoothAdapter()
        if (adapter == null) {
            bluetoothGoal = null
            linkStatus = "Bluetooth недоступен"
            return
        }
        val missing = requiredBluetoothPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            val ask = ArrayList(missing)
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                ask += Manifest.permission.POST_NOTIFICATIONS
            }
            bluetoothPermissionLauncher.launch(ask.toTypedArray())
            return
        }
        if (!adapter.isEnabled) {
            linkStatus = "Включите Bluetooth"
            startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        bluetoothGoal = null
        ready()
    }

    private fun retryBluetoothGoal() {
        val goal = bluetoothGoal ?: return
        val adapter = bluetoothAdapter() ?: return
        if (!adapter.isEnabled) return
        if (requiredBluetoothPermissions().any {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
        ) {
            return
        }
        bluetoothGoal = null
        when (goal) {
            BluetoothGoal.LEAD -> startLeadLink()
            BluetoothGoal.LUX -> openLuxMeterNow()
        }
    }

    private fun requiredBluetoothPermissions(): Array<String> {
        val permissions = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            permissions += Manifest.permission.BLUETOOTH_CONNECT
            permissions += Manifest.permission.BLUETOOTH_SCAN
            permissions += Manifest.permission.BLUETOOTH_ADVERTISE
        }
        return permissions.toTypedArray()
    }

    private fun startLeadLink() {
        if (leadClient != null) return
        if (luxPhase != LuxPhase.IDLE) cancelLuxCapture(resumeAr = true)
        remoteLuxEnabled = true
        linkStatus = "Ищем второй телефон..."
        val client = LeadLuxClient(
            context = this,
            onStatus = { status ->
                if (!isDestroyed && phoneRole == PhoneRole.LEAD && remoteLuxEnabled) linkStatus = status
            },
            onPhones = { phones ->
                if (!isDestroyed && phoneRole == PhoneRole.LEAD && remoteLuxEnabled) nearbyPhones = phones
            },
            onLux = { lux ->
                if (!isDestroyed && phoneRole == PhoneRole.LEAD) onRemoteLux(lux)
            }
        )
        leadClient = client
        client.start()
    }

    private fun stopLeadLink() {
        bluetoothGoal = null
        remoteLuxEnabled = false
        leadClient?.stop()
        leadClient = null
        nearbyPhones = emptyList()
    }

    private fun onRemoteLux(lux: Float?) {
        if (!remoteLuxEnabled) return
        if (lux == null) {
            linkStatus = "Подключено · нет замера"
            return
        }
        linkStatus = "Подключено · ${lux.toInt()} лк"
        if (!isStarted || trackingStatus != TrackingStatus.TRACKING) return
        val pose = currentPlanPose ?: return
        val point = Point2D(pose.x, pose.y)
        val last = measurementPoints.lastOrNull()?.position
        if (!LuxLink.shouldPlacePoint(last, point)) return
        measurementPoints.add(
            MeasurementPoint(
                id = measurementPoints.size + 1,
                position = point,
                timestampMs = System.currentTimeMillis(),
                lux = lux,
                rawArPose = latestArPose
            )
        )
        infoBanner = "Замер: ${lux.toInt()} лк"
        sessionLogger?.logEvent(
            "LUX",
            String.format(java.util.Locale.US, "lux=%.1f;src=bt", lux),
            point
        )
    }

    private fun openLuxMeterNow() {
        if (phoneRole == PhoneRole.LUX) return
        if (!hasCameraPermission) {
            bluetoothGoal = BluetoothGoal.LUX
            linkStatus = "Нужен доступ к камере"
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        cancelLuxCapture(resumeAr = false)
        stopLeadLink()
        phoneAttitude.stop()
        phoneRole = PhoneRole.LUX
        linkStatus = "Запуск люксометра..."
        luxReadout = "—"
        luxAimHint = HeldLuxMeter.AIM_DOWN_HINT
        glSurfaceView?.onPause()
        try {
            arSession?.pause()
        } catch (_: Throwable) {
        }
        val intent = Intent(this, LuxMeterService::class.java)
        androidx.core.content.ContextCompat.startForegroundService(this, intent)
        bindService(intent, luxServiceConnection, android.content.Context.BIND_AUTO_CREATE)
        luxServiceBound = true
        requestDiscoverable()
    }

    private fun exitLuxMeter() {
        bluetoothGoal = null
        stopLuxMeterService()
        phoneRole = PhoneRole.LEAD
        linkStatus = ""
        luxReadout = "—"
        resumePositioning()
    }

    private fun stopLuxMeterService() {
        luxService?.setUiListener(null)
        luxService = null
        if (luxServiceBound) {
            try {
                unbindService(luxServiceConnection)
            } catch (_: Throwable) {
            }
            luxServiceBound = false
        }
        stopService(Intent(this, LuxMeterService::class.java))
    }

    private fun requestDiscoverable() {
        try {
            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
            }
            startActivity(intent)
        } catch (_: SecurityException) {
            linkStatus = "Разрешите видимость по Bluetooth"
        }
    }
}
