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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.luxmaper.app.link.NearbyPhone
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
    gridModeEnabled: Boolean,
    onToggleGridMode: () -> Unit,
    hasCameraPermission: Boolean,
    onRequestPermission: () -> Unit,
    onStartFromEntrance: () -> Unit,
    onCalibrateCorridorEnd: () -> Unit,
    onAdjustCameraHeight: (Float) -> Unit,
    onToggleWallCollision: () -> Unit,
    onRestart: () -> Unit,
    remoteLuxEnabled: Boolean,
    linkStatus: String,
    nearbyPhones: List<NearbyPhone>,
    onToggleRemoteLux: () -> Unit,
    onOpenLuxMeter: () -> Unit,
    onPickPhone: (String) -> Unit
) {
    var expandCameraPreview by remember { mutableStateOf(false) }

    val roomGrids = remember(floorPlan) { MeasurementGridMath.buildRoomGrids(floorPlan) }
    val luxPointsKey = measurementPoints.map { Triple(it.id, it.position, it.lux) }
    val gridStates = remember(floorPlan, roomGrids, luxPointsKey, gridModeEnabled) {
        if (gridModeEnabled) {
            MeasurementGridMath.assignMeasurements(roomGrids, floorPlan, measurementPoints)
        } else {
            emptyMap()
        }
    }
    val coveredCells = gridStates.values.sumOf { it.coveredCount }
    val totalCells = roomGrids.values.sumOf { it.cells.size }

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
                gridModeEnabled = gridModeEnabled,
                gridStates = gridStates,
                modifier = Modifier.fillMaxSize()
            )

            // ARCore нужен живой GLSurfaceView, иначе нет кадров трекинга. Картинку не показываем.
            if (engine == PositioningEngine.ARCORE && hasCameraPermission && arSurfaceView != null) {
                AndroidView(
                    factory = { arSurfaceView },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .size(1.dp)
                )
            }

            val previewWidth = if (expandCameraPreview) 180.dp else 104.dp
            val previewHeight = if (expandCameraPreview) 240.dp else 138.dp

            if (engine == PositioningEngine.CAMERA_VIO && hasCameraPermission && cameraPreviewView != null) {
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
                    if (engine == PositioningEngine.CAMERA_VIO) {
                        CameraHeightRow(
                            cameraHeightMeters = cameraHeightMeters,
                            wallCollisionEnabled = wallCollisionEnabled,
                            onAdjustCameraHeight = onAdjustCameraHeight,
                            onToggleWallCollision = onToggleWallCollision
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    MeasurementModeRow(
                        gridModeEnabled = gridModeEnabled,
                        coveredCells = coveredCells,
                        totalCells = totalCells,
                        onSelectGridMode = { wantGrid ->
                            if (wantGrid != gridModeEnabled) onToggleGridMode()
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    RemoteLuxControls(
                        isStarted = false,
                        remoteLuxEnabled = remoteLuxEnabled,
                        linkStatus = linkStatus,
                        nearbyPhones = nearbyPhones,
                        onToggleRemoteLux = onToggleRemoteLux,
                        onOpenLuxMeter = onOpenLuxMeter,
                        onPickPhone = onPickPhone
                    )
                    Spacer(modifier = Modifier.height(10.dp))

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

                    MeasurementModeRow(
                        gridModeEnabled = gridModeEnabled,
                        coveredCells = coveredCells,
                        totalCells = totalCells,
                        onSelectGridMode = { wantGrid ->
                            if (wantGrid != gridModeEnabled) onToggleGridMode()
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    RemoteLuxControls(
                        isStarted = true,
                        remoteLuxEnabled = remoteLuxEnabled,
                        linkStatus = linkStatus,
                        nearbyPhones = nearbyPhones,
                        onToggleRemoteLux = onToggleRemoteLux,
                        onOpenLuxMeter = onOpenLuxMeter,
                        onPickPhone = onPickPhone
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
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
private fun MeasurementModeRow(
    gridModeEnabled: Boolean,
    coveredCells: Int,
    totalCells: Int,
    onSelectGridMode: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFFF1F5F9))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ModeSegmentButton(
            text = "Свободный",
            selected = !gridModeEnabled,
            onClick = { onSelectGridMode(false) },
            modifier = Modifier.weight(1f)
        )
        ModeSegmentButton(
            text = if (gridModeEnabled && totalCells > 0) {
                "По сетке ($coveredCells/$totalCells)"
            } else {
                "По сетке"
            },
            selected = gridModeEnabled,
            onClick = { onSelectGridMode(true) },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ModeSegmentButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF1E293B) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 6.dp)
    ) {
        Text(
            text = text,
            color = if (selected) Color.White else Color(0xFF475569),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun RemoteLuxControls(
    isStarted: Boolean,
    remoteLuxEnabled: Boolean,
    linkStatus: String,
    nearbyPhones: List<NearbyPhone>,
    onToggleRemoteLux: () -> Unit,
    onOpenLuxMeter: () -> Unit,
    onPickPhone: (String) -> Unit
) {
    OutlinedButton(
        onClick = onToggleRemoteLux,
        colors = if (remoteLuxEnabled) {
            ButtonDefaults.outlinedButtonColors(containerColor = Color(0xFFDCFCE7))
        } else {
            ButtonDefaults.outlinedButtonColors()
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
    ) {
        Text(
            text = if (remoteLuxEnabled) "Люкс со второго телефона: вкл" else "Люкс со второго телефона",
            fontSize = 13.sp,
            maxLines = 1
        )
    }
    if (remoteLuxEnabled) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = linkStatus.ifBlank { "Ищем второй телефон..." },
            fontSize = 12.sp,
            color = Color(0xFF334155),
            maxLines = 2
        )
        if (nearbyPhones.isNotEmpty() && !linkStatus.startsWith("Подключено")) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 132.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                nearbyPhones.forEach { phone ->
                    OutlinedButton(
                        onClick = { onPickPhone(phone.address) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                    ) {
                        Text(phone.name, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
    } else if (!isStarted) {
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onOpenLuxMeter,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
        ) {
            Text("Режим люксометра", fontSize = 13.sp)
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
