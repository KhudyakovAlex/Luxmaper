package com.luxmaper.app.ui

import android.opengl.GLSurfaceView
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.luxmaper.app.model.FloorPlan
import com.luxmaper.app.model.MeasurementPoint
import com.luxmaper.app.model.PlanPose2D
import com.luxmaper.app.model.Point2D
import com.luxmaper.app.model.PositioningEngine
import com.luxmaper.app.model.TrackingStatus
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun PositioningScreen(
    floorPlan: FloorPlan,
    engine: PositioningEngine,
    arSurfaceView: GLSurfaceView?,
    cameraPreviewView: TextureView?,
    cameraLensLabel: String,
    trackedFloorPatches: Int,
    cameraHeightMeters: Float,
    trackingStatus: TrackingStatus,
    trackingHint: String?,
    isReadyToStart: Boolean,
    isDepthSupported: Boolean,
    centerDepthMeters: Float?,
    arScaleFactor: Float,
    isStarted: Boolean,
    currentPlanPose: PlanPose2D?,
    trajectory: List<Point2D>,
    totalDistanceMeters: Float,
    wallCollisionEnabled: Boolean,
    measurementPoints: List<MeasurementPoint>,
    hasCameraPermission: Boolean,
    onRequestPermission: () -> Unit,
    onStartFromEntrance: () -> Unit,
    onCalibrateCorridorEnd: () -> Unit,
    onSelectEngine: (PositioningEngine) -> Unit,
    onAddMeasurementPoint: () -> Unit,
    onAdjustCameraHeight: (Float) -> Unit,
    onToggleWallCollision: () -> Unit,
    onRestart: () -> Unit
) {
    var expandCameraPreview by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF8FAFC))
    ) {
        StatusHeader(
            engine = engine,
            cameraLensLabel = cameraLensLabel,
            trackedFloorPatches = trackedFloorPatches,
            trackingStatus = trackingStatus,
            trackingHint = trackingHint,
            currentPlanPose = currentPlanPose,
            isStarted = isStarted,
            totalDistanceMeters = totalDistanceMeters,
            isDepthSupported = isDepthSupported,
            centerDepthMeters = centerDepthMeters
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            FloorPlanCanvas(
                floorPlan = floorPlan,
                isStarted = isStarted,
                currentPose = currentPlanPose,
                trajectory = trajectory,
                measurementPoints = measurementPoints,
                modifier = Modifier.fillMaxSize()
            )

            // Мини-окно живой камеры (ARCore или ширик Camera2)
            val previewWidth = if (expandCameraPreview) 180.dp else 104.dp
            val previewHeight = if (expandCameraPreview) 240.dp else 138.dp

            if (engine == PositioningEngine.ARCORE && hasCameraPermission && arSurfaceView != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                        .size(width = previewWidth, height = previewHeight)
                        .border(2.dp, Color(0xFF0F172A))
                        .clickable { expandCameraPreview = !expandCameraPreview }
                ) {
                    AndroidView(
                        factory = { arSurfaceView },
                        modifier = Modifier.fillMaxSize()
                    )
                    Text(
                        text = "AR",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp)
                            .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            } else if (engine == PositioningEngine.CAMERA_VIO && hasCameraPermission && cameraPreviewView != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                        .size(width = previewWidth, height = previewHeight)
                        .clip(RoundedCornerShape(12.dp))
                        .border(
                            width = 2.dp,
                            color = if (trackedFloorPatches >= 4) Color(0xFF16A34A) else Color(0xFFF59E0B),
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable { expandCameraPreview = !expandCameraPreview }
                ) {
                    AndroidView(
                        factory = { cameraPreviewView },
                        modifier = Modifier.fillMaxSize()
                    )
                    Text(
                        text = "$cameraLensLabel • т:$trackedFloorPatches",
                        color = Color.White,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp)
                            .background(Color.Black.copy(alpha = 0.68f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }

            if (!hasCameraPermission) {
                Card(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Нужен доступ к камере",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Тыльная широкоугольная камера требуется для визуального позиционирования на этаже.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = onRequestPermission) {
                            Text("Разрешить камеру")
                        }
                    }
                }
            }
        }

        Surface(
            shadowElevation = 8.dp,
            color = Color.White,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (!isStarted) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Text(
                        text = "Старт от входной двери",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = Color(0xFF0F172A)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when (engine) {
                            PositioningEngine.ARCORE -> "Прижмитесь спиной к входной двери, держите телефон в 60 см перед собой прямо по коридору и жмите «Старт»."
                            PositioningEngine.SENSORS_PDR -> "Шагомер + гироскоп (работает даже в темноте). Встаньте у входной двери (60 см) лицом в коридор и жмите «Старт»."
                            PositioningEngine.CAMERA_VIO -> "Прижмитесь спиной к входной двери, держите телефон в 60 см перед собой чуть с наклоном к полу (чтобы ширик видел пол) и жмите «Старт»."
                        },
                        fontSize = 12.5.sp,
                        color = Color(0xFF475569)
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val modes = listOf(
                            PositioningEngine.ARCORE to "ARCore",
                            PositioningEngine.SENSORS_PDR to "Шаги+Гиро",
                            PositioningEngine.CAMERA_VIO to "Ширик VIO"
                        )
                        modes.forEach { (mode, label) ->
                            val selected = engine == mode
                            if (selected) {
                                Button(
                                    onClick = { onSelectEngine(mode) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F172A)),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                ) {
                                    Text(label, fontSize = 11.5.sp, maxLines = 1)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSelectEngine(mode) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                ) {
                                    Text(label, fontSize = 11.5.sp, maxLines = 1)
                                }
                            }
                        }
                    }

                    if (engine == PositioningEngine.CAMERA_VIO) {
                        Spacer(modifier = Modifier.height(8.dp))
                        CameraHeightRow(
                            cameraHeightMeters = cameraHeightMeters,
                            wallCollisionEnabled = wallCollisionEnabled,
                            onAdjustCameraHeight = onAdjustCameraHeight,
                            onToggleWallCollision = onToggleWallCollision
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onStartFromEntrance,
                        enabled = isReadyToStart,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                    ) {
                        Text(
                            text = if (isReadyToStart) "Старт" else "Запуск камеры и датчиков...",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp)
                ) {
                    if (engine == PositioningEngine.CAMERA_VIO) {
                        CameraHeightRow(
                            cameraHeightMeters = cameraHeightMeters,
                            wallCollisionEnabled = wallCollisionEnabled,
                            onAdjustCameraHeight = onAdjustCameraHeight,
                            onToggleWallCollision = onToggleWallCollision
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onAddMeasurementPoint,
                            enabled = currentPlanPose != null,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF97316)),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier
                                .weight(1.35f)
                                .height(48.dp)
                        ) {
                            val nextCp = floorPlan.testCheckpoints.firstOrNull { cp ->
                                measurementPoints.none { it.targetCheckpointId == cp.id }
                            }
                            val btnLabel = if (nextCp != null) {
                                "Я в точке ${nextCp.id}"
                            } else {
                                "Точка (${measurementPoints.size})"
                            }
                            Text(btnLabel, fontSize = 13.sp, maxLines = 1)
                        }

                        if (engine == PositioningEngine.ARCORE || engine == PositioningEngine.SENSORS_PDR) {
                            OutlinedButton(
                                onClick = onCalibrateCorridorEnd,
                                enabled = currentPlanPose != null,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier
                                    .weight(1.1f)
                                    .height(48.dp)
                            ) {
                                Text(
                                    text = when {
                                        engine == PositioningEngine.ARCORE && arScaleFactor != 1f ->
                                            String.format(Locale.US, "×%.2f", arScaleFactor)
                                        engine == PositioningEngine.SENSORS_PDR && arScaleFactor != 1f ->
                                            String.format(Locale.US, "%.0f см", arScaleFactor * 100f)
                                        else -> "Конец кор."
                                    },
                                    fontSize = 12.sp,
                                    maxLines = 1
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = onRestart,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier
                                .weight(0.9f)
                                .height(48.dp)
                        ) {
                            Text("Заново", fontSize = 13.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraHeightRow(
    cameraHeightMeters: Float,
    wallCollisionEnabled: Boolean,
    onAdjustCameraHeight: (Float) -> Unit,
    onToggleWallCollision: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "Высота: ${(cameraHeightMeters * 100f).roundToInt()} см",
            fontSize = 13.sp,
            color = Color(0xFF334155),
            fontWeight = FontWeight.Medium
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = { onAdjustCameraHeight((cameraHeightMeters - 0.10f).coerceIn(0.60f, 1.80f)) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Text("-10", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = { onAdjustCameraHeight((cameraHeightMeters + 0.10f).coerceIn(0.60f, 1.80f)) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Text("+10", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = onToggleWallCollision,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Text(if (wallCollisionEnabled) "Стены: Вкл" else "Стены: Выкл", fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun StatusHeader(
    engine: PositioningEngine,
    cameraLensLabel: String,
    trackedFloorPatches: Int,
    trackingStatus: TrackingStatus,
    trackingHint: String?,
    currentPlanPose: PlanPose2D?,
    isStarted: Boolean,
    totalDistanceMeters: Float,
    isDepthSupported: Boolean,
    centerDepthMeters: Float?
) {
    val engineName = when (engine) {
        PositioningEngine.ARCORE -> "ARCore"
        PositioningEngine.CAMERA_VIO -> cameraLensLabel.ifBlank { "Ширик + Гиро" }
        PositioningEngine.SENSORS_PDR -> "Датчики"
    }

    val (dotColor, statusText) = when (trackingStatus) {
        TrackingStatus.TRACKING -> Color(0xFF16A34A) to "$engineName: готов"
        TrackingStatus.INITIALIZING -> Color(0xFFF59E0B) to "$engineName: запуск..."
        TrackingStatus.PAUSED -> Color(0xFFEF4444) to "$engineName: пауза"
        TrackingStatus.UNAVAILABLE -> Color(0xFFEF4444) to "$engineName недоступен"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0F172A))
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = statusText,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            val suffix = when {
                engine == PositioningEngine.CAMERA_VIO -> " • т:$trackedFloorPatches"
                centerDepthMeters != null -> String.format(Locale.US, " • D:%.2f м", centerDepthMeters)
                isDepthSupported -> " • Depth"
                else -> ""
            }
            val coordsText = if (isStarted && currentPlanPose != null) {
                String.format(
                    Locale.US,
                    "X:%.2f Y:%.2f • %.1f м%s",
                    currentPlanPose.x,
                    currentPlanPose.y,
                    totalDistanceMeters,
                    suffix
                )
            } else {
                "Старт: (5.40, 6.60) м$suffix"
            }
            Text(
                text = coordsText,
                color = Color(0xFFCBD5E1),
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false
            )
        }

        // Фиксированная строка подсказки (высота шапки не прыгает при появлении/исчезновении подсказки)
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = trackingHint ?: "",
            color = Color(0xFFFDE68A),
            fontSize = 11.sp,
            maxLines = 1
        )
    }
}
