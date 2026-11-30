package com.orvix.smarthome

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

object SaraState {
    var mode by mutableStateOf("NORMAL")
    var samples by mutableStateOf(0)
    var recording by mutableStateOf(false)
    var msg by mutableStateOf("")
    private var loaded = false

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("orvix_settings", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(ctx)
        mode = p.getString("sara_mode", "NORMAL") ?: "NORMAL"
        samples = p.getInt("sara_samples", 0).coerceIn(0, 6)
    }

    fun setMode(ctx: Context, v: String) {
        mode = v
        prefs(ctx).edit().putString("sara_mode", v).apply()
    }

    fun setSamples(ctx: Context, v: Int) {
        samples = v.coerceIn(0, 6)
        prefs(ctx).edit().putInt("sara_samples", samples).apply()
    }

    fun resetTraining(ctx: Context) {
        File(ctx.filesDir, "sara").deleteRecursively()
        setSamples(ctx, 0)
    }

    fun greeting(bn: Boolean): String =
        if (mode == "GF") (if (bn) "হ্যাঁ সোনা!" else "Yes sweetheart!") else "Hey Boss!"
}

object SaraTrainer {
    private const val RATE = 16000
    private const val SECONDS = 2

    @SuppressLint("MissingPermission")
    fun record(ctx: Context, index: Int, onDone: (Boolean, String) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            var ok = false
            var err = ""
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                val buf = maxOf(minBuf, 4096)
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf * 2
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    err = "mic"
                } else {
                    val total = RATE * SECONDS
                    val data = ShortArray(total)
                    rec.startRecording()
                    var read = 0
                    while (read < total) {
                        val n = rec.read(data, read, minOf(2048, total - read))
                        if (n <= 0) break
                        read += n
                    }
                    rec.stop()
                    rec.release()
                    var peak = 0
                    for (i in 0 until read) peak = maxOf(peak, abs(data[i].toInt()))
                    if (read < total / 2) {
                        err = "short"
                    } else if (peak < 1500) {
                        err = "quiet"
                    } else {
                        val dir = File(ctx.filesDir, "sara")
                        dir.mkdirs()
                        val bb = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until read) bb.putShort(data[i])
                        FileOutputStream(File(dir, "sample_$index.pcm")).use { it.write(bb.array()) }
                        ok = true
                    }
                }
            } catch (e: Exception) {
                err = "error"
            }
            main.post { onDone(ok, err) }
        }.start()
    }
}

@Composable
fun SaraSettingsSection(lang: Lang) {
    val g = LocalGlass.current
    val ctx = LocalContext.current
    val bn = lang == Lang.BN

    LaunchedEffect(Unit) { SaraState.load(ctx) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        SaraState.msg = if (granted) {
            if (bn) "অনুমতি পেয়েছি, আবার রেকর্ড চাপুন" else "Permission granted, tap record again"
        } else {
            if (bn) "মাইক্রোফোনের অনুমতি লাগবে" else "Microphone permission is needed"
        }
    }

    fun startRecord() {
        if (SaraState.recording) return
        if (VoiceState.listening) {
            SaraState.msg = if (bn) "আগে ভয়েস কন্ট্রোল বন্ধ করুন" else "Stop voice control first"
            return
        }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val n = SaraState.samples + 1
        SaraState.recording = true
        SaraState.msg = if (bn) "বলুন: Hello Sara ($n/6)" else "Say: Hello Sara ($n/6)"
        SaraTrainer.record(ctx, n) { ok, err ->
            SaraState.recording = false
            if (ok) {
                SaraState.setSamples(ctx, n)
                SaraState.msg = if (n >= 6) {
                    if (bn) "ট্রেনিং সম্পূর্ণ!" else "Training complete!"
                } else {
                    if (bn) "হয়েছে $n/6, পরেরটা রেকর্ড করুন" else "Done $n/6, record the next one"
                }
            } else {
                SaraState.msg = when (err) {
                    "quiet" -> if (bn) "আওয়াজ খুব কম, আবার বলুন" else "Too quiet, try again"
                    "short" -> if (bn) "রেকর্ড অসম্পূর্ণ, আবার চেষ্টা করুন" else "Recording too short, try again"
                    "mic" -> if (bn) "মাইক চালু করা যায়নি" else "Could not open the microphone"
                    else -> if (bn) "রেকর্ডে সমস্যা হয়েছে" else "Recording error"
                }
            }
        }
    }

    Text("Sara AI", color = g.text, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(10.dp))
    Text(if (bn) "ব্যক্তিত্ব" else "Personality", color = g.subText, fontSize = 13.sp)
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassChip(if (bn) "নরমাল মোড" else "Normal Mode", SaraState.mode == "NORMAL") {
            SaraState.setMode(ctx, "NORMAL")
        }
        GlassChip(if (bn) "গার্লফ্রেন্ড মোড" else "Girlfriend Mode", SaraState.mode == "GF") {
            SaraState.setMode(ctx, "GF")
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(SaraState.greeting(bn), color = g.text, fontSize = 14.sp)

    Spacer(Modifier.height(16.dp))
    Text(
        if (bn) "Wake Word ট্রেনিং: \"Hello Sara\"" else "Wake word training: \"Hello Sara\"",
        color = g.subText, fontSize = 13.sp
    )
    Spacer(Modifier.height(6.dp))
    Text("${SaraState.samples}/6", color = g.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(6.dp))
    Box(
        Modifier.fillMaxWidth().height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Gray.copy(alpha = 0.35f))
    ) {
        Box(
            Modifier.fillMaxWidth(SaraState.samples / 6f).fillMaxHeight()
                .background(Color(0xFF4CAF50))
        )
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (SaraState.samples < 6) {
            val label = if (SaraState.recording) {
                if (bn) "শুনছি..." else "Listening..."
            } else {
                if (bn) "রেকর্ড ${SaraState.samples + 1}/6" else "Record ${SaraState.samples + 1}/6"
            }
            GlassChip(label, SaraState.recording) { startRecord() }
        }
        if (SaraState.samples > 0) {
            GlassChip(if (bn) "আবার শুরু" else "Retrain", false) {
                if (!SaraState.recording) {
                    SaraState.resetTraining(ctx)
                    SaraState.msg = ""
                }
            }
        }
    }
    if (SaraState.msg.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text(SaraState.msg, color = g.subText, fontSize = 12.sp)
    }
}
