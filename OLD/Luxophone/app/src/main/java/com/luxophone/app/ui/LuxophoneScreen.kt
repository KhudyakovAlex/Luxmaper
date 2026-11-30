package com.luxophone.app.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luxophone.app.calibration.CalibrationCurve
import com.luxophone.app.calibration.CalibrationPoint
import java.util.Locale
import kotlin.math.min

enum class BackCapturePhase {
    IDLE,
    MEASURING,
    DONE_WAIT_FLIP_BACK
}

data class MeasurementSnapshot(
    val rawMain90: Double,
    val spreadPct: Double,
    val timestampMs: Long
)

@Composable
fun LuxophoneScreen(
    hasCameraPermission: Boolean,
    calibrationPoints: List<CalibrationPoint>,
    savedRecordCount: Int,
    lastSnapshot: MeasurementSnapshot?,
    hasUnsavedSnapshot: Boolean,
    capturePhase: BackCapturePhase,
    armedCalibrationLux: Double?,
    onRequestPermission: () -> Unit,
    onSaveCurrentSnapshot: (Double) -> Unit,
    onArmCalibration: (Double?) -> Unit
) {
    val context = LocalContext.current
    val versionName = remember {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        info.versionName.orEmpty()
    }
    val curve = remember(calibrationPoints) { CalibrationCurve(calibrationPoints) }
    val measuredLux: Double? = remember(lastSnapshot, curve) {
        lastSnapshot?.takeIf { it.rawMain90 > 0.0 }?.let { curve.evaluateLinear(it.rawMain90).lux }
    }

    var refLuxInput by remember { mutableStateOf("") }
    val parsedLux = refLuxInput.toDoubleOrNull()

    // Очищаем поле после автоматического сохранения по перевороту
    LaunchedEffect(armedCalibrationLux, savedRecordCount) {
        if (armedCalibrationLux == null && capturePhase == BackCapturePhase.DONE_WAIT_FLIP_BACK) {
            refLuxInput = ""
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        if (!hasCameraPermission) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "Нужен доступ к камере",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = onRequestPermission) {
                    Text("Разрешить камеру")
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. Одно крупное поле показаний — линейная кривая Осн 90% RAW
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        if (capturePhase == BackCapturePhase.MEASURING) {
                            Text(
                                text = "ЗАМЕР…",
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(12.dp))
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(0.75f))
                        } else {
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = measuredLux?.let { formatLux(it) } ?: "—",
                                    fontSize = 72.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.primary,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "лк",
                                    fontSize = 24.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 12.dp)
                                )
                            }
                            if (lastSnapshot != null) {
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "±%.2f%%  •  сохранено: %d",
                                        lastSnapshot.spreadPct,
                                        savedRecordCount
                                    ),
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            } else {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = if (savedRecordCount > 0) {
                                        "Переверните для замера • сохранено: $savedRecordCount"
                                    } else {
                                        "Переверните экраном вниз для замера"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // 2. Поле ввода эталона + крупная кнопка ЗАПИСАТЬ
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (refLuxInput.isEmpty()) "Эталон (лк)" else "$refLuxInput лк",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                            color = if (refLuxInput.isEmpty()) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )

                        val isArmed = armedCalibrationLux != null
                        Button(
                            onClick = {
                                when {
                                    isArmed -> onArmCalibration(null)
                                    parsedLux != null && parsedLux > 0.0 -> {
                                        if (hasUnsavedSnapshot) {
                                            onSaveCurrentSnapshot(parsedLux)
                                            refLuxInput = ""
                                        } else {
                                            onArmCalibration(parsedLux)
                                        }
                                    }
                                }
                            },
                            enabled = isArmed || (parsedLux != null && parsedLux > 0.0),
                            colors = if (isArmed) {
                                ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                        ) {
                            Text(
                                text = if (isArmed) "Переверни!" else "ЗАПИСАТЬ",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // 3. Постоянная цифровая клавиатура
                NumericKeypad(
                    onDigit = { d ->
                        if (refLuxInput.length < 8) {
                            refLuxInput += d
                        }
                    },
                    onDot = {
                        if (!refLuxInput.contains('.')) {
                            refLuxInput = if (refLuxInput.isEmpty()) "0." else "$refLuxInput."
                        }
                    },
                    onBackspace = {
                        if (refLuxInput.isNotEmpty()) {
                            refLuxInput = refLuxInput.dropLast(1)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                // Ненажимаемое поле внизу экрана
                Spacer(modifier = Modifier.height(192.dp))
            }
        }

        if (versionName.isNotEmpty()) {
            Text(
                text = versionName,
                modifier = Modifier.align(Alignment.BottomCenter),
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun NumericKeypad(
    onDigit: (String) -> Unit,
    onDot: () -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rows = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf(".", "0", "⌫")
    )

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                row.forEach { key ->
                    Button(
                        onClick = {
                            when (key) {
                                "." -> onDot()
                                "⌫" -> onBackspace()
                                else -> onDigit(key)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text(
                            text = key,
                            fontSize = 23.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

private fun formatLux(lux: Double): String {
    if (!lux.isFinite() || lux < 0.0) return "0"
    return when {
        lux < 10.0 -> String.format(Locale.US, "%.1f", lux)
        lux < 1000.0 -> String.format(Locale.US, "%.0f", lux)
        else -> {
            val rounded = min(lux, 9_999_999.0).toLong()
            String.format(Locale.US, "%,d", rounded).replace(',', ' ')
        }
    }
}
