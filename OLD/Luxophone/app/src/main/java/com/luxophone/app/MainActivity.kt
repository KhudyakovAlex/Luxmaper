package com.luxophone.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.luxophone.app.calibration.CalibrationChannel
import com.luxophone.app.calibration.CalibrationCurve
import com.luxophone.app.calibration.CalibrationPoint
import com.luxophone.app.calibration.CalibrationRepository
import com.luxophone.app.calibration.VerificationRecord
import com.luxophone.app.camera.CameraLens
import com.luxophone.app.camera.CameraMeterState
import com.luxophone.app.camera.FlipDetector
import com.luxophone.app.camera.FrontCameraMeter
import com.luxophone.app.photometry.PhotometryMath
import com.luxophone.app.ui.BackCapturePhase
import com.luxophone.app.ui.LuxophoneScreen
import com.luxophone.app.ui.MeasurementSnapshot
import com.luxophone.app.ui.theme.LuxophoneTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private lateinit var cameraMeter: FrontCameraMeter
    private lateinit var flipDetector: FlipDetector
    private lateinit var calibrationRepository: CalibrationRepository

    private var hasCameraPermission by mutableStateOf(false)
    private var main90Points by mutableStateOf<List<CalibrationPoint>>(emptyList())
    private var savedRecordCount by mutableIntStateOf(0)

    private var lastSnapshot by mutableStateOf<MeasurementSnapshot?>(null)
    private var snapshotSavedToLog by mutableStateOf(false)
    private var backCapturePhase by mutableStateOf(BackCapturePhase.IDLE)
    private var armedReferenceLux by mutableStateOf<Double?>(null)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            cameraMeter.start(CameraLens.BACK)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        cameraMeter = FrontCameraMeter(this)
        flipDetector = FlipDetector(this)
        calibrationRepository = CalibrationRepository(this)

        // Загружаем базовую калибровку Осн 90% (убираем выброс 540 лк и поправляем x10 точку 650 -> 6500 лк)
        val loaded = calibrationRepository.loadPoints(CalibrationChannel.MAIN_90)
        val cleaned = loaded
            .filterNot { it.id == OUTLIER_POINT_ID }
            .map { pt ->
                if (pt.id == X10_POINT_ID && pt.referenceLux < 1000.0) {
                    pt.copy(referenceLux = pt.referenceLux * 10.0)
                } else {
                    pt
                }
            }
        if (cleaned != loaded) {
            calibrationRepository.savePoints(CalibrationChannel.MAIN_90, cleaned)
        }
        main90Points = cleaned
        savedRecordCount = calibrationRepository.loadVerificationLog().size
        hasCameraPermission = checkCameraPermission()

        setContent {
            LuxophoneTheme {
                val isFaceDown by flipDetector.isFaceDown.collectAsState()

                // Автоматический замер Основной камерой (90% кадра, чистый RAW) по перевороту
                LaunchedEffect(isFaceDown, hasCameraPermission) {
                    if (!hasCameraPermission) return@LaunchedEffect

                    if (isFaceDown) {
                        // 1. Перевернули экраном вниз -> пик старта
                        backCapturePhase = BackCapturePhase.MEASURING
                        triggerBeepAndVibrate(isFinished = false)

                        waitForBackCamera(timeoutMs = 2000L)
                        // Задержка 2 с на успокоение телефона и подбор ступени выдержки 50 Гц
                        delay(2000L)

                        // Замер 1 с: 5 замеров с шагом 200 мс -> среднее и разброс (%)
                        val samples90 = mutableListOf<Double>()
                        repeat(5) {
                            val st = cameraMeter.state.value
                            if (st is CameraMeterState.Running && st.lens == CameraLens.BACK) {
                                if (st.sample.rawSignal90 > 0.0) {
                                    samples90.add(st.sample.rawSignal90)
                                }
                            }
                            delay(200L)
                        }

                        val avgRaw90 = samples90.takeIf { it.isNotEmpty() }?.average() ?: 0.0
                        val spread90 = PhotometryMath.computeSpreadPercent(samples90)

                        if (avgRaw90 > 0.0) {
                            val snap = MeasurementSnapshot(
                                rawMain90 = avgRaw90,
                                spreadPct = spread90,
                                timestampMs = System.currentTimeMillis()
                            )
                            lastSnapshot = snap
                            snapshotSavedToLog = false

                            // Если эталон был взведён до переворота -> сразу сохраняем в лог замеров
                            val targetLux = armedReferenceLux
                            if (targetLux != null && targetLux > 0.0) {
                                appendVerification(snap, targetLux)
                                snapshotSavedToLog = true
                                armedReferenceLux = null
                            }
                        }

                        // 2. Замер завершён -> двойной пик, можно переворачивать и смотреть
                        backCapturePhase = BackCapturePhase.DONE_WAIT_FLIP_BACK
                        triggerBeepAndVibrate(isFinished = true)
                    } else {
                        backCapturePhase = BackCapturePhase.IDLE
                    }
                }

                LuxophoneScreen(
                    hasCameraPermission = hasCameraPermission,
                    calibrationPoints = main90Points,
                    savedRecordCount = savedRecordCount,
                    lastSnapshot = lastSnapshot,
                    hasUnsavedSnapshot = lastSnapshot != null && !snapshotSavedToLog,
                    capturePhase = backCapturePhase,
                    armedCalibrationLux = armedReferenceLux,
                    onRequestPermission = {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onSaveCurrentSnapshot = { referenceLux ->
                        val snap = lastSnapshot
                        if (snap != null && referenceLux > 0.0) {
                            appendVerification(snap, referenceLux)
                            snapshotSavedToLog = true
                            triggerBeepAndVibrate(isFinished = false)
                        }
                    },
                    onArmCalibration = { lux ->
                        armedReferenceLux = lux
                    }
                )
            }
        }
    }

    private suspend fun waitForBackCamera(timeoutMs: Long): Boolean {
        var waited = 0L
        while (waited < timeoutMs) {
            val st = cameraMeter.state.value
            if (st is CameraMeterState.Running && st.lens == CameraLens.BACK) {
                return true
            }
            if (st is CameraMeterState.Error) {
                return false
            }
            delay(50L)
            waited += 50L
        }
        return false
    }

    private fun appendVerification(snap: MeasurementSnapshot, referenceLux: Double) {
        val measured = CalibrationCurve(main90Points).evaluateLinear(snap.rawMain90).lux
        val record = VerificationRecord(
            timestampMs = System.currentTimeMillis(),
            rawSignal = snap.rawMain90,
            measuredLux = measured,
            referenceLux = referenceLux,
            spreadPct = snap.spreadPct
        )
        val updated = calibrationRepository.appendVerificationRecord(record)
        savedRecordCount = updated.size
    }

    override fun onStart() {
        super.onStart()
        hasCameraPermission = checkCameraPermission()
        flipDetector.start()
        if (hasCameraPermission) {
            cameraMeter.start(CameraLens.BACK)
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onStop() {
        super.onStop()
        flipDetector.stop()
        cameraMeter.stop()
    }

    private fun checkCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    @Suppress("DEPRECATION")
    private fun triggerBeepAndVibrate(isFinished: Boolean) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (isFinished) {
                    vibrator.vibrate(
                        VibrationEffect.createWaveform(longArrayOf(0, 100, 80, 150), -1)
                    )
                } else {
                    vibrator.vibrate(
                        VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE)
                    )
                }
            } else {
                vibrator.vibrate(if (isFinished) 200L else 60L)
            }
        } catch (_: Exception) {
        }

        try {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 95)
            if (isFinished) {
                tone.startTone(ToneGenerator.TONE_PROP_ACK, 260)
            } else {
                tone.startTone(ToneGenerator.TONE_PROP_BEEP, 130)
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val OUTLIER_POINT_ID = 1795536139392L
        private const val X10_POINT_ID = 1795537546308L
    }
}
