package com.luxmaper.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luxmaper.app.camera.HeldLuxMeter

@Composable
fun LuxMeterScreen(
    luxText: String,
    aimHint: String,
    linkStatus: String,
    onShowPhone: () -> Unit,
    onBack: () -> Unit
) {
    val aimedUp = aimHint.startsWith(HeldLuxMeter.AIMED_HINT_PREFIX)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F172A))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Люксометр",
            color = Color(0xFFCBD5E1),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = luxText,
            color = Color.White,
            fontSize = 88.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "лк",
            color = Color(0xFFCBD5E1),
            fontSize = 22.sp
        )
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = aimHint,
            color = if (aimedUp) Color(0xFF86EFAC) else Color(0xFFFDE68A),
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = linkStatus,
            color = Color(0xFFCBD5E1),
            fontSize = 15.sp,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(28.dp))
        OutlinedButton(
            onClick = onShowPhone,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            border = BorderStroke(1.dp, Color(0xFFCBD5E1)),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text("Снова показать по Bluetooth")
        }
        Spacer(modifier = Modifier.height(10.dp))
        Button(
            onClick = onBack,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Text("К местоположению", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}
