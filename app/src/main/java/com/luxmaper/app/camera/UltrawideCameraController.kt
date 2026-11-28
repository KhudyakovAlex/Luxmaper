package com.luxmaper.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import com.luxmaper.app.positioning.CameraIntrinsics
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan

data class SelectedCameraInfo(
    val openCameraId: String,
    val physicalCameraId: String?,
    val horizontalFovDeg: Float,
    val zoomRatio: Float,
    val sensorOrientationDeg: Int,
    val label: String
)

/**
 * Контроллер тыльной широкоугольной камеры (ширик) на базе Camera2.
 * Основная тыльная камера (ID 0) остаётся свободной для люксометра.
 *
 * Поиск ширика выполняется по трём механизмам (покрывает Xiaomi/Redmi/Samsung/Pixel):
 * 1. Прямой перебор cameraIdList + скрытых Xiaomi auxiliary IDs ("2", "3", "4", "20".."23").
 * 2. Поиск физического ширика внутри logical multi-camera (physicalCameraIds + OutputConfiguration).
 * 3. Резерв: zoomRatio < 0.85× на логической камере (Android 11+).
 */
class UltrawideCameraController(
    private val context: Context,
    private val onCameraSelected: (SelectedCameraInfo) -> Unit,
    private val onLumaFrame: (ByteArray, CameraIntrinsics) -> Unit,
    private val onError: (String) -> Unit,
    private val onBrightness: ((meanLuma: Float, exposureNs: Long, iso: Int) -> Unit)? = null
) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    private var previewTextureView: TextureView? = null
    private var candidateList: List<SelectedCameraInfo> = emptyList()
    private var candidateIndex: Int = 0
    private var selectedInfo: SelectedCameraInfo? = null
    private var activeIntrinsics: CameraIntrinsics? = null

    @Volatile
    private var isStarted = false

    @Volatile
    private var openInFlight = false

    /** Камера уже попросила close(), ждём onClosed, чтобы отдать её ARCore. */
    @Volatile
    private var awaitingCallbackClose = false

    @Volatile
    private var releaseLatch: CountDownLatch? = null

    @Volatile
    private var lastExposureNs: Long = 0L

    @Volatile
    private var lastIso: Int = 0

    private val targetWidth = 160
    private val targetHeight = 120
    private val lumaBuffer = ByteArray(targetWidth * targetHeight)

    fun attachPreview(textureView: TextureView) {
        previewTextureView = textureView
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                if (isStarted && cameraDevice != null) {
                    createCaptureSession()
                } else if (isStarted && cameraDevice == null) {
                    openCurrentCandidate()
                }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }

        if (isStarted && textureView.isAvailable && cameraDevice != null && captureSession == null) {
            createCaptureSession()
        }
    }

    fun start() {
        if (isStarted) return
        isStarted = true

        startBackgroundThread()
        candidateList = buildUltrawideCandidates()
        candidateIndex = 0

        if (candidateList.isEmpty()) {
            onError("Тыльный ширик не найден")
            return
        }
        openCurrentCandidate()
    }

    /**
     * Закрывает камеру и ждёт onClosed (до 1.2 с).
     * После возврата объектив можно сразу открывать в ARCore.
     */
    fun stop() {
        val handler = backgroundHandler
        if (!isStarted && cameraDevice == null && !openInFlight && !awaitingCallbackClose && handler == null) {
            return
        }
        isStarted = false
        val latch = CountDownLatch(1)
        releaseLatch = latch

        val release = Runnable {
            try {
                captureSession?.close()
            } catch (_: Throwable) {
            }
            captureSession = null
            try {
                imageReader?.close()
            } catch (_: Throwable) {
            }
            imageReader = null

            val device = cameraDevice
            if (device != null) {
                awaitingCallbackClose = true
                cameraDevice = null
                try {
                    device.close()
                } catch (_: Throwable) {
                    awaitingCallbackClose = false
                    signalReleased()
                }
            } else if (!openInFlight && !awaitingCallbackClose) {
                signalReleased()
            }
        }

        if (handler != null) {
            handler.post(release)
        } else {
            release.run()
        }

        try {
            latch.await(1200, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
        releaseLatch = null
        stopBackgroundThread()
        cameraDevice = null
        captureSession = null
        imageReader = null
        awaitingCallbackClose = false
        openInFlight = false
    }

    private fun signalReleased() {
        releaseLatch?.countDown()
    }

    private fun buildUltrawideCandidates(): List<SelectedCameraInfo> {
        val candidates = ArrayList<SelectedCameraInfo>()
        val seenKeys = HashSet<String>()

        fun inspectBackCamera(
            openId: String,
            physicalId: String?,
            allowZoomFallback: Boolean
        ) {
            val inspectId = physicalId ?: openId
            val key = "$openId:${physicalId.orEmpty()}"
            if (!seenKeys.add(key)) return

            val chars = try {
                cameraManager.getCameraCharacteristics(inspectId)
            } catch (_: Throwable) {
                return
            }

            if (chars.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) {
                return
            }

            val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (focalLengths == null || focalLengths.isEmpty() || sensorSize == null) return

            val minFocal = focalLengths.minOrNull() ?: return
            if (minFocal <= 0f || sensorSize.width <= 0f) return

            val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val sensorPixelsW = activeRect?.width() ?: 0

            // Отсекаем 2 МП макро-сенсоры (обычно <= 1600 px шириной с ближним фокусом)
            val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            val baseFovDeg = Math.toDegrees(2.0 * atan(sensorSize.width / (2.0 * minFocal))).toFloat()
            val isLikelyMacro = (sensorPixelsW in 1..1700 && baseFovDeg < 85f) || (baseFovDeg < 62f && minFocus > 8f)
            if (isLikelyMacro) return

            var zoomRatio = 1.0f
            var effectiveFovDeg = baseFovDeg
            if (allowZoomFallback && physicalId == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val zoomRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                if (zoomRange != null && zoomRange.lower < 0.85f) {
                    zoomRatio = zoomRange.lower.coerceAtLeast(0.5f)
                    val tanHalf = (sensorSize.width / (2.0 * minFocal)) / zoomRatio
                    effectiveFovDeg = Math.toDegrees(2.0 * atan(tanHalf)).toFloat()
                }
            }

            val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val label = when {
                zoomRatio < 0.85f -> String.format("Ширик %.1f× (%.0f°)", zoomRatio, effectiveFovDeg)
                effectiveFovDeg >= 88f -> String.format("Ширик #%s (%.0f°)", inspectId, effectiveFovDeg)
                else -> String.format("Камера #%s (%.0f°)", inspectId, effectiveFovDeg)
            }

            candidates.add(
                SelectedCameraInfo(
                    openCameraId = openId,
                    physicalCameraId = physicalId,
                    horizontalFovDeg = effectiveFovDeg,
                    zoomRatio = zoomRatio,
                    sensorOrientationDeg = orientation,
                    label = label
                )
            )
        }

        // 1. Стандартный список камер + их physicalCameraIds (Android 9+)
        for (id in cameraManager.cameraIdList) {
            inspectBackCamera(openId = id, physicalId = null, allowZoomFallback = true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val chars = try {
                    cameraManager.getCameraCharacteristics(id)
                } catch (_: Throwable) {
                    null
                }
                val physIds = chars?.physicalCameraIds ?: emptySet()
                for (physId in physIds) {
                    // Пробуем и прямое открытие физического ширика, и через родительскую логическую камеру
                    inspectBackCamera(openId = physId, physicalId = null, allowZoomFallback = false)
                    inspectBackCamera(openId = id, physicalId = physId, allowZoomFallback = false)
                }
            }
        }

        // 2. Скрытые Xiaomi/Qualcomm auxiliary IDs для ширика ("2", "3", "4", "20", "21", "22", "23")
        val xiaomiProbeIds = listOf("2", "3", "4", "20", "21", "22", "23")
        for (probeId in xiaomiProbeIds) {
            inspectBackCamera(openId = probeId, physicalId = null, allowZoomFallback = false)
        }

        // Сортируем: приоритет максимальному углу обзора (ширику), при равном FOV — выделенному физическому ширику (не ID 0)
        return candidates.sortedWith(
            compareByDescending<SelectedCameraInfo> { it.horizontalFovDeg }
                .thenByDescending { it.openCameraId != "0" || it.physicalCameraId != null }
        )
    }

    @SuppressLint("MissingPermission")
    private fun openCurrentCandidate() {
        val handler = backgroundHandler ?: return
        if (candidateIndex >= candidateList.size) {
            onError("Не удалось открыть ни одну тыльную камеру")
            return
        }

        val info = candidateList[candidateIndex]
        selectedInfo = info
        onCameraSelected(info)

        try {
            openInFlight = true
            cameraManager.openCamera(
                info.openCameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        openInFlight = false
                        if (!isStarted) {
                            awaitingCallbackClose = true
                            device.close()
                            return
                        }
                        cameraDevice = device
                        createCaptureSession()
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        openInFlight = false
                        if (cameraDevice == device) cameraDevice = null
                        awaitingCallbackClose = true
                        device.close()
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        openInFlight = false
                        if (cameraDevice == device) cameraDevice = null
                        awaitingCallbackClose = true
                        device.close()
                        if (!isStarted) return
                        tryNextCandidate("Камера #${info.openCameraId} недоступна (код $error)")
                    }

                    override fun onClosed(device: CameraDevice) {
                        if (cameraDevice == device) cameraDevice = null
                        awaitingCallbackClose = false
                        if (!isStarted) signalReleased()
                    }
                },
                handler
            )
        } catch (e: Exception) {
            openInFlight = false
            if (!isStarted) {
                signalReleased()
                return
            }
            tryNextCandidate("Камера #${info.openCameraId}: ${e.message}")
        }
    }

    private fun tryNextCandidate(reason: String) {
        if (!isStarted) return
        candidateIndex += 1
        if (candidateIndex < candidateList.size) {
            openCurrentCandidate()
        } else {
            onError(reason)
        }
    }

    private fun createCaptureSession() {
        val device = cameraDevice ?: return
        val info = selectedInfo ?: return
        val handler = backgroundHandler ?: return

        try {
            val charsId = info.physicalCameraId ?: info.openCameraId
            val chars = cameraManager.getCameraCharacteristics(charsId)
            val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val yuvSizes = streamMap?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
            val captureSize = chooseBestSmallSize(yuvSizes)

            activeIntrinsics = computeIntrinsics(chars, info)

            imageReader?.close()
            val reader = ImageReader.newInstance(
                captureSize.width,
                captureSize.height,
                ImageFormat.YUV_420_888,
                2
            )
            reader.setOnImageAvailableListener({ r ->
                val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val intr = activeIntrinsics ?: return@setOnImageAvailableListener
                    downsampleYPlane(image.planes[0], image.width, image.height, lumaBuffer)
                    onLumaFrame(lumaBuffer, intr)
                    onBrightness?.let { callback ->
                        var sum = 0
                        for (sample in lumaBuffer) sum += sample.toInt() and 0xFF
                        val mean = sum.toFloat() / (lumaBuffer.size * 255f)
                        callback(mean, lastExposureNs, lastIso)
                    }
                } finally {
                    image.close()
                }
            }, handler)
            imageReader = reader

            val surfaces = ArrayList<Surface>(2)
            surfaces.add(reader.surface)

            val tv = previewTextureView
            if (tv != null && tv.isAvailable) {
                val st = tv.surfaceTexture
                if (st != null) {
                    st.setDefaultBufferSize(captureSize.width, captureSize.height)
                    surfaces.add(Surface(st))
                }
            }

            val stateCallback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (!isStarted || cameraDevice == null) {
                        session.close()
                        return
                    }
                    captureSession = session
                    try {
                        val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            surfaces.forEach { addTarget(it) }
                            set(
                                CaptureRequest.CONTROL_AF_MODE,
                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                            )
                            set(
                                CaptureRequest.CONTROL_AE_MODE,
                                CaptureRequest.CONTROL_AE_MODE_ON
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && info.zoomRatio < 0.99f) {
                                set(CaptureRequest.CONTROL_ZOOM_RATIO, info.zoomRatio)
                            }
                        }
                        session.setRepeatingRequest(
                            req.build(),
                            object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureCompleted(
                                    session: CameraCaptureSession,
                                    request: CaptureRequest,
                                    result: TotalCaptureResult
                                ) {
                                    result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastExposureNs = it }
                                    result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastIso = it }
                                }
                            },
                            handler
                        )
                    } catch (e: Exception) {
                        onError("Ошибка потока камеры: ${e.message}")
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    device.close()
                    cameraDevice = null
                    tryNextCandidate("Не удалось настроить сессию ширика #${info.openCameraId}")
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && info.physicalCameraId != null) {
                val outputs = surfaces.map { surface ->
                    OutputConfiguration(surface).apply {
                        setPhysicalCameraId(info.physicalCameraId)
                    }
                }
                val executor = Executor { command -> handler.post(command) }
                val sessionConfig = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputs,
                    executor,
                    stateCallback
                )
                device.createCaptureSession(sessionConfig)
            } else {
                @Suppress("DEPRECATION")
                device.createCaptureSession(surfaces, stateCallback, handler)
            }
        } catch (e: Exception) {
            device.close()
            cameraDevice = null
            tryNextCandidate("Ошибка конфигурации ширика: ${e.message}")
        }
    }

    private fun computeIntrinsics(
        chars: CameraCharacteristics,
        info: SelectedCameraInfo
    ): CameraIntrinsics {
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: 1.8f
        val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val sensorW = sensorSize?.width ?: 4.8f
        val sensorH = sensorSize?.height ?: 3.6f

        val effectiveFocal = focal * info.zoomRatio
        val fx = (effectiveFocal / sensorW) * targetWidth
        val fy = (effectiveFocal / sensorH) * targetHeight

        return CameraIntrinsics(
            width = targetWidth,
            height = targetHeight,
            fx = fx.coerceIn(35f, 400f),
            fy = fy.coerceIn(35f, 400f),
            cx = targetWidth * 0.5f,
            cy = targetHeight * 0.5f,
            sensorOrientationDeg = info.sensorOrientationDeg
        )
    }

    private fun chooseBestSmallSize(sizes: Array<Size>): Size {
        val preferred = sizes
            .filter { it.width in 320..960 && it.height in 240..720 }
            .minByOrNull { abs(it.width - 640) + abs(it.height - 480) }
        return preferred ?: sizes.minByOrNull { it.width * it.height } ?: Size(640, 480)
    }

    private fun downsampleYPlane(
        plane: android.media.Image.Plane,
        srcW: Int,
        srcH: Int,
        dst: ByteArray
    ) {
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val limit = buf.limit()

        var outIdx = 0
        for (y in 0 until targetHeight) {
            val srcY = (y * srcH) / targetHeight
            val rowOffset = srcY * rowStride
            for (x in 0 until targetWidth) {
                val srcX = (x * srcW) / targetWidth
                val idx = rowOffset + srcX * pixelStride
                dst[outIdx++] = if (idx in 0 until limit) buf.get(idx) else 0
            }
        }
    }

    private fun startBackgroundThread() {
        backgroundThread = HandlerThread("LuxmaperCameraThread").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join(500)
        } catch (_: InterruptedException) {
        }
        backgroundThread = null
        backgroundHandler = null
    }
}
