package com.luxophone.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.TonemapCurve
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import com.luxophone.app.photometry.BayerPattern
import com.luxophone.app.photometry.CieYWeights
import com.luxophone.app.photometry.FrameSample
import com.luxophone.app.photometry.PhotometryMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

enum class CameraLens(val label: String) {
    FRONT("Фронт"),
    BACK("Основная"),
    BACK_ULTRAWIDE("Ширик")
}

sealed interface CameraMeterState {
    data object Idle : CameraMeterState
    data object Starting : CameraMeterState
    data class Running(
        val lens: CameraLens,
        val sample: FrameSample,
        val smoothedRawSignal: Double,
        val hasExposureMetadata: Boolean,
        val isExposureLocked: Boolean,
        val isRawSensor: Boolean
    ) : CameraMeterState
    data class Error(val message: String) : CameraMeterState
}

/**
 * Фотометрический измеритель на базе Camera2 API.
 *
 * Приоритетно читает чистый ImageFormat.RAW_SENSOR (10..14-битные отсчёты АЦП прямо с матрицы
 * с вычетом blackLevel и нормировкой на whiteLevel, полностью минуя ISP/HDR/гамму/AWB).
 * Если RAW не поддерживается устройством — автоматически использует YUV_420_888 с линейным тонмапом.
 */
class FrontCameraMeter(private val context: Context) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private val _state = MutableStateFlow<CameraMeterState>(CameraMeterState.Idle)
    val state: StateFlow<CameraMeterState> = _state.asStateFlow()

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    private var activeLens: CameraLens = CameraLens.BACK
    private var defaultAperture: Float = 2.0f
    private var smoothedRaw: Double = 0.0
    private var isStarted: Boolean = false

    // Оптимальные фиксированные параметры камеры
    private var useRawSensor: Boolean = false
    private var rawBlackLevels: DoubleArray = doubleArrayOf(64.0, 64.0, 64.0, 64.0)
    private var rawWhiteLevel: Double = 1023.0
    private var bayerPattern: BayerPattern = BayerPattern.RGGB
    private var cieYWeights: CieYWeights = PhotometryMath.DEFAULT_CIE_Y_WEIGHTS

    private var supportsManualSensor: Boolean = false
    private var supportsLinearTonemap: Boolean = false
    private var supportsDaylightAwb: Boolean = false
    private var supportsAwbLock: Boolean = false
    private var supportsEdgeOff: Boolean = false
    private var supportsFixedFocus: Boolean = false

    private var fixedIso: Int = 50
    private var exposureStepsNs: List<Long> = listOf(10_000_000L)
    @Volatile
    private var currentStepIndex: Int = 0
    @Volatile
    private var isExposureLocked: Boolean = false

    // Гистерезис и защита от переходного процесса при смене ступени выдержки
    private var consecutiveHighFrames: Int = 0
    private var consecutiveLowFrames: Int = 0
    private var settleFramesRemaining: Int = 0

    private data class ExposureMeta(
        val exposureTimeNs: Long,
        val iso: Int,
        val aperture: Float,
        val postRawBoost: Int,
        val dynamicBlackLevels: DoubleArray?,
        val hasRealMetadata: Boolean
    )

    private val metaByTimestamp = ConcurrentHashMap<Long, ExposureMeta>()
    @Volatile
    private var latestMeta: ExposureMeta? = null

    private val linearTonemapCurve = TonemapCurve(
        floatArrayOf(0f, 0f, 1f, 1f),
        floatArrayOf(0f, 0f, 1f, 1f),
        floatArrayOf(0f, 0f, 1f, 1f)
    )

    fun setLens(lens: CameraLens) {
        if (activeLens == lens) return
        val wasStarted = isStarted
        activeLens = lens
        isExposureLocked = false
        if (wasStarted) {
            stop()
            start(lens)
        }
    }

    fun setExposureLocked(locked: Boolean) {
        isExposureLocked = locked
        consecutiveHighFrames = 0
        consecutiveLowFrames = 0
    }

    fun stepExposure(delta: Int) {
        if (!supportsManualSensor || exposureStepsNs.isEmpty()) return
        val next = (currentStepIndex + delta).coerceIn(0, exposureStepsNs.lastIndex)
        if (next != currentStepIndex) {
            isExposureLocked = true
            applyExposureStep(next)
        }
    }

    @SuppressLint("MissingPermission")
    fun start(lens: CameraLens = activeLens) {
        activeLens = lens
        if (isStarted) return
        isStarted = true
        smoothedRaw = 0.0
        metaByTimestamp.clear()
        latestMeta = null
        consecutiveHighFrames = 0
        consecutiveLowFrames = 0
        settleFramesRemaining = 2
        _state.value = CameraMeterState.Starting

        val cameraId = findCameraId(lens)
        if (cameraId == null) {
            isStarted = false
            _state.value = CameraMeterState.Error("Камера (${lens.label}) не найдена")
            return
        }

        val characteristics = try {
            cameraManager.getCameraCharacteristics(cameraId)
        } catch (e: Exception) {
            isStarted = false
            _state.value = CameraMeterState.Error("Ошибка чтения параметров камеры: ${e.message}")
            return
        }

        configureCapabilities(characteristics)

        val format = if (useRawSensor) ImageFormat.RAW_SENSOR else ImageFormat.YUV_420_888
        val size = pickAnalysisSize(characteristics, format)
        Log.i(
            TAG,
            "Starting ${lens.label} (id=$cameraId) format=${if (useRawSensor) "RAW_SENSOR" else "YUV"} " +
                "size=${size.width}x${size.height} cfa=$bayerPattern " +
                "cieY=(${"%.4f".format(cieYWeights.wR)}, ${"%.4f".format(cieYWeights.wG)}, ${"%.4f".format(cieYWeights.wB)}) " +
                "fromMatrix=${cieYWeights.fromCameraMatrix} white=$rawWhiteLevel iso=$fixedIso f/$defaultAperture"
        )

        val thread = HandlerThread("LuxophoneCamera").apply { start() }
        backgroundThread = thread
        val handler = Handler(thread.looper)
        backgroundHandler = handler

        val reader = ImageReader.newInstance(size.width, size.height, format, 3)
        reader.setOnImageAvailableListener({ r ->
            val image = try {
                r.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener

            try {
                if (image.format == ImageFormat.RAW_SENSOR) {
                    processRawImage(image)
                } else {
                    processYuvImage(image)
                }
            } finally {
                image.close()
            }
        }, handler)
        imageReader = reader

        try {
            cameraManager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (!isStarted) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        createCaptureSession(camera, reader, handler)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        cameraDevice = null
                        _state.value = CameraMeterState.Error("Камера отключена системой")
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        cameraDevice = null
                        _state.value = CameraMeterState.Error("Ошибка камеры (код $error)")
                    }
                },
                handler
            )
        } catch (e: SecurityException) {
            stop()
            _state.value = CameraMeterState.Error("Нет разрешения на камеру")
        } catch (e: Exception) {
            stop()
            _state.value = CameraMeterState.Error("Не удалось открыть камеру: ${e.message}")
        }
    }

    fun stop() {
        isStarted = false
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null

        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null

        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null

        backgroundThread?.quitSafely()
        backgroundThread = null
        backgroundHandler = null

        metaByTimestamp.clear()
        latestMeta = null
        _state.value = CameraMeterState.Idle
    }

    private fun configureCapabilities(characteristics: CameraCharacteristics) {
        val apertures = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
        // Минимальное f-число = максимально открытая диафрагма
        defaultAperture = apertures?.filter { it > 0f }?.minOrNull() ?: 2.0f

        val caps = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val hasManualCap = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        val hasRawCap = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)

        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val rawSizes = map?.getOutputSizes(ImageFormat.RAW_SENSOR)
        useRawSensor = hasRawCap && !rawSizes.isNullOrEmpty()

        rawWhiteLevel = (characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023)
            .coerceAtLeast(255)
            .toDouble()
        val blPattern = characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        rawBlackLevels = if (blPattern != null) {
            doubleArrayOf(
                blPattern.getOffsetForIndex(0, 0).toDouble().coerceAtLeast(0.0),
                blPattern.getOffsetForIndex(1, 0).toDouble().coerceAtLeast(0.0),
                blPattern.getOffsetForIndex(0, 1).toDouble().coerceAtLeast(0.0),
                blPattern.getOffsetForIndex(1, 1).toDouble().coerceAtLeast(0.0)
            )
        } else {
            doubleArrayOf(64.0, 64.0, 64.0, 64.0)
        }

        bayerPattern = when (characteristics.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)) {
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> BayerPattern.GRBG
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> BayerPattern.GBRG
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> BayerPattern.BGGR
            else -> BayerPattern.RGGB
        }

        cieYWeights = extractCieYWeights(characteristics)

        val isoRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val expRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)

        supportsManualSensor = hasManualCap && isoRange != null && expRange != null
        if (supportsManualSensor && isoRange != null && expRange != null) {
            fixedIso = isoRange.lower.coerceAtLeast(25)
            exposureStepsNs = PhotometryMath.buildExposureSteps(expRange.lower, expRange.upper)
            currentStepIndex = (exposureStepsNs.size / 2).coerceIn(0, exposureStepsNs.lastIndex)
        } else {
            fixedIso = 100
            exposureStepsNs = listOf(10_000_000L)
            currentStepIndex = 0
        }

        val tonemapModes = characteristics.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: IntArray(0)
        supportsLinearTonemap = tonemapModes.contains(CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)

        val awbModes = characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: IntArray(0)
        supportsDaylightAwb = awbModes.contains(CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT)
        supportsAwbLock = characteristics.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true

        val edgeModes = characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
        supportsEdgeOff = edgeModes.contains(CameraMetadata.EDGE_MODE_OFF)

        val afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val minFocusDist = characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        supportsFixedFocus = afModes.contains(CameraMetadata.CONTROL_AF_MODE_OFF) && minFocusDist > 0f
    }

    @Suppress("DEPRECATION")
    private fun createCaptureSession(
        camera: CameraDevice,
        reader: ImageReader,
        handler: Handler
    ) {
        try {
            val surface = reader.surface
            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (!isStarted) {
                            session.close()
                            return
                        }
                        captureSession = session
                        submitRepeatingRequest()
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        _state.value = CameraMeterState.Error("Не удалось настроить сессию камеры")
                    }
                },
                handler
            )
        } catch (e: Exception) {
            _state.value = CameraMeterState.Error("Ошибка создания сессии: ${e.message}")
        }
    }

    private fun applyExposureStep(newIndex: Int) {
        val handler = backgroundHandler ?: return
        handler.post {
            if (!isStarted) return@post
            currentStepIndex = newIndex.coerceIn(0, exposureStepsNs.lastIndex)
            consecutiveHighFrames = 0
            consecutiveLowFrames = 0
            settleFramesRemaining = 2
            submitRepeatingRequest()
        }
    }

    private fun submitRepeatingRequest() {
        val camera = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = imageReader?.surface ?: return
        val handler = backgroundHandler ?: return

        try {
            val template = if (supportsManualSensor) {
                CameraDevice.TEMPLATE_MANUAL
            } else {
                CameraDevice.TEMPLATE_PREVIEW
            }
            val builder = camera.createCaptureRequest(template).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_EFFECT_MODE, CameraMetadata.CONTROL_EFFECT_MODE_OFF)
                set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_DISABLED)

                if (supportsEdgeOff) {
                    set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                }

                // Фиксируем фокус на бесконечность
                if (supportsFixedFocus) {
                    set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, 0.0f)
                }

                // Фиксируем баланс белого (для YUV; в RAW не влияет на матрицу)
                if (supportsDaylightAwb) {
                    set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT)
                } else {
                    set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
                    if (supportsAwbLock) {
                        set(CaptureRequest.CONTROL_AWB_LOCK, true)
                    }
                }

                // Линейный тонмап (для YUV; в RAW не применяется)
                if (!useRawSensor && supportsLinearTonemap) {
                    set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
                    set(CaptureRequest.TONEMAP_CURVE, linearTonemapCurve)
                }

                // Фиксируем ISO, максимально открытую диафрагму и ступень выдержки
                if (supportsManualSensor) {
                    set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                    set(CaptureRequest.SENSOR_SENSITIVITY, fixedIso)
                    set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureStepsNs[currentStepIndex])
                    set(CaptureRequest.LENS_APERTURE, defaultAperture)
                    set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
                } else {
                    set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                }
            }

            session.setRepeatingRequest(builder.build(), captureCallback, handler)
        } catch (e: Exception) {
            _state.value = CameraMeterState.Error("Ошибка запуска захвата: ${e.message}")
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val ts = result.get(TotalCaptureResult.SENSOR_TIMESTAMP) ?: 0L
            val exposureNs = result.get(TotalCaptureResult.SENSOR_EXPOSURE_TIME)
            val iso = result.get(TotalCaptureResult.SENSOR_SENSITIVITY)
            val aperture = result.get(TotalCaptureResult.LENS_APERTURE) ?: defaultAperture
            val boost = result.get(TotalCaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100
            val dynBlack = result.get(TotalCaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
                ?.takeIf { it.size == 4 }
                ?.let {
                    doubleArrayOf(
                        it[0].toDouble().coerceAtLeast(0.0),
                        it[1].toDouble().coerceAtLeast(0.0),
                        it[2].toDouble().coerceAtLeast(0.0),
                        it[3].toDouble().coerceAtLeast(0.0)
                    )
                }

            val hasRealMeta = exposureNs != null && exposureNs > 0L && iso != null && iso > 0
            val meta = ExposureMeta(
                exposureTimeNs = exposureNs?.takeIf { it > 0L }
                    ?: exposureStepsNs.getOrElse(currentStepIndex) { 10_000_000L },
                iso = iso?.takeIf { it > 0 } ?: fixedIso,
                aperture = aperture.takeIf { it > 0f } ?: defaultAperture,
                postRawBoost = boost.coerceAtLeast(100),
                dynamicBlackLevels = dynBlack,
                hasRealMetadata = hasRealMeta
            )
            latestMeta = meta
            if (ts > 0L) {
                metaByTimestamp[ts] = meta
                if (metaByTimestamp.size > 24) {
                    val oldestKey = metaByTimestamp.keys.minOrNull()
                    if (oldestKey != null) metaByTimestamp.remove(oldestKey)
                }
            }
        }
    }

    /**
     * Чтение чистых 10..14-битных отсчётов АЦП из ImageFormat.RAW_SENSOR (16-bit LE).
     * Раздельно накапливает 4 канала ячейки Байера 2x2 с поканальным вычетом blackLevel
     * и вычисляет фотометрическую яркость CIE Y (кривая видности V(λ)) по матрицам Camera2.
     */
    private fun processRawImage(image: Image) {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride.coerceAtLeast(2)
        val width = image.width
        val height = image.height

        val meta = metaByTimestamp.remove(image.timestamp) ?: latestMeta ?: ExposureMeta(
            exposureTimeNs = exposureStepsNs.getOrElse(currentStepIndex) { 10_000_000L },
            iso = fixedIso,
            aperture = defaultAperture,
            postRawBoost = 100,
            dynamicBlackLevels = null,
            hasRealMetadata = false
        )

        val blacks = meta.dynamicBlackLevels ?: rawBlackLevels
        val b00 = blacks[0]
        val b01 = blacks[1]
        val b10 = blacks[2]
        val b11 = blacks[3]
        val avgBlack = (b00 + b01 + b10 + b11) * 0.25
        val avgDenom = (rawWhiteLevel - avgBlack).coerceAtLeast(1.0)
        val overThreshold = (avgBlack + avgDenom * 0.96).toInt()
        val underThreshold = (avgBlack + avgDenom * 0.015).toInt()

        // Чётные границы для сохранения выравнивания 2x2 ячеек Байера
        val outerStartX = ((width * 5) / 100) and 1.inv()
        val outerEndX = (((width * 95) / 100) - 1) and 1.inv()
        val outerStartY = ((height * 5) / 100) and 1.inv()
        val outerEndY = (((height * 95) / 100) - 1) and 1.inv()

        val innerStartX = (width / 4) and 1.inv()
        val innerEndX = ((width * 3) / 4) and 1.inv()
        val innerStartY = (height / 4) and 1.inv()
        val innerEndY = ((height * 3) / 4) and 1.inv()

        // Шаг кратный 2 (~100x75 ячеек 2x2 = ~30 000 пикселей за < 2 мс)
        val step = ((width / 100).coerceAtLeast(4)) and 1.inv()

        var sum00_50 = 0L
        var sum01_50 = 0L
        var sum10_50 = 0L
        var sum11_50 = 0L
        var overCount50 = 0
        var underCount50 = 0
        var count50 = 0

        var sum00_90 = 0L
        var sum01_90 = 0L
        var sum10_90 = 0L
        var sum11_90 = 0L
        var count90 = 0

        val capacity = buffer.limit()
        var y = outerStartY
        while (y < outerEndY) {
            val row0 = y * rowStride
            val row1 = (y + 1) * rowStride
            val inInnerY = y in innerStartY until innerEndY
            var x = outerStartX
            while (x < outerEndX) {
                val i00 = row0 + x * pixelStride
                val i01 = i00 + pixelStride
                val i10 = row1 + x * pixelStride
                val i11 = i10 + pixelStride
                if (i11 + 1 < capacity) {
                    val p00 = (buffer.get(i00).toInt() and 0xFF) or ((buffer.get(i00 + 1).toInt() and 0xFF) shl 8)
                    val p01 = (buffer.get(i01).toInt() and 0xFF) or ((buffer.get(i01 + 1).toInt() and 0xFF) shl 8)
                    val p10 = (buffer.get(i10).toInt() and 0xFF) or ((buffer.get(i10 + 1).toInt() and 0xFF) shl 8)
                    val p11 = (buffer.get(i11).toInt() and 0xFF) or ((buffer.get(i11 + 1).toInt() and 0xFF) shl 8)

                    sum00_90 += p00
                    sum01_90 += p01
                    sum10_90 += p10
                    sum11_90 += p11
                    count90++

                    if (inInnerY && x in innerStartX until innerEndX) {
                        sum00_50 += p00
                        sum01_50 += p01
                        sum10_50 += p10
                        sum11_50 += p11
                        if (p00 >= overThreshold || p01 >= overThreshold || p10 >= overThreshold || p11 >= overThreshold) {
                            overCount50++
                        }
                        if (((p00 + p01 + p10 + p11) shr 2) <= underThreshold) {
                            underCount50++
                        }
                        count50++
                    }
                }
                x += step
            }
            y += step
        }

        if (count50 == 0 || count90 == 0) return

        val d00 = (rawWhiteLevel - b00).coerceAtLeast(1.0)
        val d01 = (rawWhiteLevel - b01).coerceAtLeast(1.0)
        val d10 = (rawWhiteLevel - b10).coerceAtLeast(1.0)
        val d11 = (rawWhiteLevel - b11).coerceAtLeast(1.0)

        val inv50 = 1.0 / count50.toDouble()
        val meanLinearY50 = PhotometryMath.bayerMeansToCieY(
            c00 = ((sum00_50 * inv50 - b00) / d00).coerceAtLeast(0.0),
            c01 = ((sum01_50 * inv50 - b01) / d01).coerceAtLeast(0.0),
            c10 = ((sum10_50 * inv50 - b10) / d10).coerceAtLeast(0.0),
            c11 = ((sum11_50 * inv50 - b11) / d11).coerceAtLeast(0.0),
            pattern = bayerPattern,
            weights = cieYWeights
        )

        val inv90 = 1.0 / count90.toDouble()
        val meanLinearY90 = PhotometryMath.bayerMeansToCieY(
            c00 = ((sum00_90 * inv90 - b00) / d00).coerceAtLeast(0.0),
            c01 = ((sum01_90 * inv90 - b01) / d01).coerceAtLeast(0.0),
            c10 = ((sum10_90 * inv90 - b10) / d10).coerceAtLeast(0.0),
            c11 = ((sum11_90 * inv90 - b11) / d11).coerceAtLeast(0.0),
            pattern = bayerPattern,
            weights = cieYWeights
        )

        val overFrac = overCount50.toDouble() / count50.toDouble()
        val underFrac = underCount50.toDouble() / count50.toDouble()

        // Для RAW postRawBoost не применяется к самим данным сенсора -> 100
        finalizeMeasurement(
            timestampNs = image.timestamp,
            meanY = meanLinearY50 * 255.0,
            meanLinearY50 = meanLinearY50,
            meanLinearY90 = meanLinearY90,
            overFrac = overFrac,
            underFrac = underFrac,
            meta = meta.copy(postRawBoost = 100),
            isRaw = true
        )
    }

    private fun processYuvImage(image: Image) {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val width = image.width
        val height = image.height

        val outerStartX = (width * 5) / 100
        val outerEndX = (width * 95) / 100
        val outerStartY = (height * 5) / 100
        val outerEndY = (height * 95) / 100

        val innerStartX = width / 4
        val innerEndX = (width * 3) / 4
        val innerStartY = height / 4
        val innerEndY = (height * 3) / 4
        val step = if (width >= 640) 4 else 2

        var sumY50 = 0L
        var sumLinearY50 = 0.0
        var overCount50 = 0
        var underCount50 = 0
        var count50 = 0

        var sumLinearY90 = 0.0
        var count90 = 0

        val capacity = buffer.limit()
        var y = outerStartY
        while (y < outerEndY) {
            val rowOffset = y * rowStride
            val inInnerY = y in innerStartY until innerEndY
            var x = outerStartX
            while (x < outerEndX) {
                val idx = rowOffset + x * pixelStride
                if (idx < capacity) {
                    val yVal = buffer.get(idx).toInt() and 0xFF
                    val linY = PhotometryMath.byteYToLinear(yVal, alreadyLinear = supportsLinearTonemap)
                    sumLinearY90 += linY
                    count90++
                    if (inInnerY && x in innerStartX until innerEndX) {
                        sumY50 += yVal
                        sumLinearY50 += linY
                        if (yVal >= 250) overCount50++
                        if (yVal <= 5) underCount50++
                        count50++
                    }
                }
                x += step
            }
            y += step
        }

        if (count50 == 0 || count90 == 0) return

        val meanY = sumY50.toDouble() / count50.toDouble()
        val meanLinearY50 = sumLinearY50 / count50.toDouble()
        val meanLinearY90 = sumLinearY90 / count90.toDouble()
        val overFrac = overCount50.toDouble() / count50.toDouble()
        val underFrac = underCount50.toDouble() / count50.toDouble()

        val meta = metaByTimestamp.remove(image.timestamp) ?: latestMeta ?: ExposureMeta(
            exposureTimeNs = exposureStepsNs.getOrElse(currentStepIndex) { 10_000_000L },
            iso = fixedIso,
            aperture = defaultAperture,
            postRawBoost = 100,
            dynamicBlackLevels = null,
            hasRealMetadata = false
        )

        finalizeMeasurement(
            timestampNs = image.timestamp,
            meanY = meanY,
            meanLinearY50 = meanLinearY50,
            meanLinearY90 = meanLinearY90,
            overFrac = overFrac,
            underFrac = underFrac,
            meta = meta,
            isRaw = false
        )
    }

    private fun finalizeMeasurement(
        timestampNs: Long,
        meanY: Double,
        meanLinearY50: Double,
        meanLinearY90: Double,
        overFrac: Double,
        underFrac: Double,
        meta: ExposureMeta,
        isRaw: Boolean
    ) {
        if (settleFramesRemaining > 0) {
            settleFramesRemaining--
            return
        }

        // Авто-переключение дискретной ступени выдержки с гистерезисом
        if (supportsManualSensor && !isExposureLocked && exposureStepsNs.size > 1) {
            val isTooBright = if (isRaw) {
                meanLinearY50 > 0.78 || overFrac > 0.03
            } else {
                meanY > 215.0 || overFrac > 0.05
            }
            val isTooDark = if (isRaw) {
                meanLinearY50 < 0.05
            } else {
                meanY < 18.0
            }

            if (isTooBright && currentStepIndex > 0) {
                consecutiveHighFrames++
                consecutiveLowFrames = 0
                if (consecutiveHighFrames >= 2) {
                    applyExposureStep(currentStepIndex - 1)
                    return
                }
            } else if (isTooDark && currentStepIndex < exposureStepsNs.lastIndex) {
                consecutiveLowFrames++
                consecutiveHighFrames = 0
                if (consecutiveLowFrames >= 2) {
                    applyExposureStep(currentStepIndex + 1)
                    return
                }
            } else {
                consecutiveHighFrames = 0
                consecutiveLowFrames = 0
            }
        }

        val rawSignal = PhotometryMath.computeRawSignal(
            meanLinearY = meanLinearY50,
            exposureTimeNs = meta.exposureTimeNs,
            iso = meta.iso,
            aperture = meta.aperture,
            postRawBoost = meta.postRawBoost
        )

        val rawSignal90 = PhotometryMath.computeRawSignal(
            meanLinearY = meanLinearY90,
            exposureTimeNs = meta.exposureTimeNs,
            iso = meta.iso,
            aperture = meta.aperture,
            postRawBoost = meta.postRawBoost
        )

        smoothedRaw = if (smoothedRaw <= 0.0) {
            rawSignal
        } else {
            val ratio = if (rawSignal > smoothedRaw) {
                rawSignal / smoothedRaw
            } else {
                smoothedRaw / rawSignal.coerceAtLeast(1e-12)
            }
            val alpha = if (ratio > 1.35) 0.55 else 0.22
            smoothedRaw * (1.0 - alpha) + rawSignal * alpha
        }

        val sample = FrameSample(
            timestampNs = timestampNs,
            meanY = meanY,
            meanLinearY = meanLinearY50,
            exposureTimeNs = meta.exposureTimeNs,
            iso = meta.iso,
            aperture = meta.aperture,
            postRawBoost = meta.postRawBoost,
            overexposedFraction = overFrac,
            underexposedFraction = underFrac,
            rawSignal = rawSignal,
            rawSignal90 = rawSignal90,
            isManualSensor = supportsManualSensor,
            isLinearTonemap = isRaw || supportsLinearTonemap,
            isFixedAwb = isRaw || supportsDaylightAwb || supportsAwbLock,
            isFixedFocus = supportsFixedFocus,
            exposureStepIndex = currentStepIndex,
            exposureStepCount = exposureStepsNs.size,
            isCieYWeighted = isRaw
        )

        _state.value = CameraMeterState.Running(
            lens = activeLens,
            sample = sample,
            smoothedRawSignal = smoothedRaw,
            hasExposureMetadata = meta.hasRealMetadata,
            isExposureLocked = isExposureLocked,
            isRawSensor = isRaw
        )
    }

    private fun findCameraId(lens: CameraLens): String? {
        val targetFacing = when (lens) {
            CameraLens.FRONT -> CameraMetadata.LENS_FACING_FRONT
            CameraLens.BACK, CameraLens.BACK_ULTRAWIDE -> CameraMetadata.LENS_FACING_BACK
        }
        return try {
            val candidates = cameraManager.cameraIdList.filter { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.LENS_FACING) == targetFacing
            }
            if (candidates.isEmpty()) return null

            when (lens) {
                CameraLens.FRONT -> candidates.first()
                CameraLens.BACK -> {
                    candidates.minByOrNull { id ->
                        val chars = cameraManager.getCameraCharacteristics(id)
                        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                        val manualPenalty = if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) 0f else 10f
                        val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.filter { it > 0f }?.minOrNull() ?: 4.0f
                        manualPenalty + aperture
                    }
                }
                CameraLens.BACK_ULTRAWIDE -> {
                    candidates.minByOrNull { id ->
                        val chars = cameraManager.getCameraCharacteristics(id)
                        chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                            ?.filter { it > 0f }
                            ?.minOrNull() ?: 99f
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun pickAnalysisSize(characteristics: CameraCharacteristics, format: Int): Size {
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(format) ?: return Size(320, 240)
        if (format == ImageFormat.RAW_SENSOR) {
            // Для RAW берём минимальный доступный размер сенсора (обычно 1 размер на сенсор)
            return sizes.minByOrNull { it.width * it.height } ?: sizes.first()
        }
        val targetPixels = 320 * 240
        return sizes
            .filter { it.width >= 160 && it.height >= 120 }
            .minByOrNull { abs(it.width * it.height - targetPixels) }
            ?: sizes.minByOrNull { it.width * it.height }
            ?: Size(320, 240)
    }

    private fun extractCieYWeights(characteristics: CameraCharacteristics): CieYWeights {
        val ill1 = characteristics.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)
        val ill2 = characteristics.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()

        val cm1 = characteristics.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)?.toRowMajorArray()
        val cc1 = characteristics.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)?.toRowMajorArray()
        val cm2 = characteristics.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)?.toRowMajorArray()
        val cc2 = characteristics.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)?.toRowMajorArray()

        // Предпочитаем дневной эталонный источник (D65/D55/D50/D75/DAYLIGHT) — он равномернее покрывает V(λ)
        val preferSecond = cm2 != null && (
            (isDaylightIlluminant(ill2) && !isDaylightIlluminant(ill1)) || cm1 == null
        )
        val primary = if (preferSecond) {
            PhotometryMath.computeCieYWeights(cm2, cc2)
        } else {
            PhotometryMath.computeCieYWeights(cm1, cc1)
        }
        if (primary.fromCameraMatrix) return primary

        return if (preferSecond) {
            PhotometryMath.computeCieYWeights(cm1, cc1)
        } else {
            PhotometryMath.computeCieYWeights(cm2, cc2)
        }
    }

    private fun isDaylightIlluminant(illuminant: Int?): Boolean {
        return when (illuminant) {
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_DAYLIGHT,
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D50,
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D55,
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D65,
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D75 -> true
            else -> false
        }
    }

    private fun ColorSpaceTransform.toRowMajorArray(): DoubleArray? {
        val out = DoubleArray(9)
        for (row in 0..2) {
            for (col in 0..2) {
                val r = getElement(col, row)
                if (r.denominator == 0) return null
                out[row * 3 + col] = r.numerator.toDouble() / r.denominator.toDouble()
            }
        }
        return out
    }

    companion object {
        private const val TAG = "LuxophoneCamera"
    }
}
