package com.orvix.smarthome

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

@Composable
fun RelayTimerCard(relay: RelayEntity) {
    val g = LocalGlass.current
    val ctx = LocalContext.current
    val timers = TimerManager.timers.collectAsState().value
    val now = TimerManager.now.collectAsState().value
    val active = timers[relay.id]

    var amountText by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf(false) }
    var turnOn by remember { mutableStateOf(!relay.isOn) }
    var pendingStart by remember { mutableStateOf<(() -> Unit)?>(null) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        pendingStart?.invoke()
        pendingStart = null
    }

    GlassCard(Modifier.fillMaxWidth()) {
        Text("Timer", color = g.text, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
        if (active != null) {
            Text(
                TimerManager.format(active.endAt - now),
                color = g.text, fontSize = 34.sp, fontWeight = FontWeight.Bold
            )
            Text(
                if (active.turnOn) "Will turn ON when finished" else "Will turn OFF when finished",
                color = g.subText, fontSize = 13.sp
            )
            Spacer(Modifier.height(12.dp))
            GlassButton("Cancel timer") { TimerManager.cancel(relay.id) }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassChip("Turn ON", turnOn) { turnOn = true }
                GlassChip("Turn OFF", !turnOn) { turnOn = false }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { v -> amountText = v.filter { c -> c.isDigit() }.take(4) },
                    label = { Text("After") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                GlassChip("Sec", !minutes) { minutes = false }
                GlassChip("Min", minutes) { minutes = true }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassChip("10 sec", false) { amountText = "10"; minutes = false }
                GlassChip("30 sec", false) { amountText = "30"; minutes = false }
                GlassChip("1 min", false) { amountText = "1"; minutes = true }
                GlassChip("5 min", false) { amountText = "5"; minutes = true }
                GlassChip("10 min", false) { amountText = "10"; minutes = true }
            }
            Spacer(Modifier.height(12.dp))
            GlassButton("Start timer") {
                val amount = amountText.toLongOrNull() ?: 0L
                val seconds = (if (minutes) amount * 60 else amount).coerceAtMost(86400L)
                if (seconds > 0) {
                    val go = { TimerManager.start(ctx, relay.id, seconds, turnOn, relay.name) }
                    val need = Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    if (need) {
                        pendingStart = go
                        permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        go()
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Keeps running in the background with a notification (max 24 hours).",
                color = g.subText, fontSize = 12.sp
            )
        }
    }
}
