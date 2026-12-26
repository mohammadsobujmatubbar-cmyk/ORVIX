package com.orvix.smarthome

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class RelayTimer(
    val relayId: Long,
    val endAt: Long,
    val turnOn: Boolean,
    val label: String
)

object TimerManager {
    val timers = MutableStateFlow<Map<Long, RelayTimer>>(emptyMap())
    val now = MutableStateFlow(System.currentTimeMillis())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private var tick: Job? = null

    fun start(ctx: Context, relayId: Long, seconds: Long, turnOn: Boolean, label: String = "") {
        if (seconds <= 0) return
        val app = ctx.applicationContext
        jobs.remove(relayId)?.cancel()
        val end = System.currentTimeMillis() + seconds * 1000
        timers.update { it + (relayId to RelayTimer(relayId, end, turnOn, label)) }
        now.value = System.currentTimeMillis()
        ensureTicker()
        TimerService.sync(app)
        jobs[relayId] = scope.launch {
            delay(seconds * 1000)
            fire(app, relayId, turnOn)
        }
    }

    fun cancel(relayId: Long) {
        jobs.remove(relayId)?.cancel()
        timers.update { it - relayId }
    }

    private fun ensureTicker() {
        if (tick?.isActive == true) return
        tick = scope.launch {
            while (timers.value.isNotEmpty()) {
                now.value = System.currentTimeMillis()
                delay(1000)
            }
        }
    }

    // আগে কমান্ড পাঠানো, তারপর টাইমার মোছা: Service আগেই বন্ধ হয়ে যেন কমান্ড না কাটে
    private suspend fun fire(ctx: Context, relayId: Long, turnOn: Boolean) {
        try {
            val dao = OrvixDatabase.get(ctx).dao()
            val relay = dao.observeRelays().first().firstOrNull { it.id == relayId } ?: return
            val dev = dao.observeDevices().first().firstOrNull { it.id == relay.deviceId } ?: return
            runRelayCmd(dev, relay, turnOn) { dao.updateRelay(it) }
        } finally {
            jobs.remove(relayId)
            timers.update { it - relayId }
        }
    }

    fun format(remainingMs: Long): String {
        val s = (remainingMs / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
    }
}
