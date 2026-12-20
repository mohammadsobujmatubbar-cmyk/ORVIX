package com.orvix.smarthome

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

object StatusListener {
    private const val PORT = 4210
    private const val IGNORE_MS = 3000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val toggled = ConcurrentHashMap<Long, Long>()
    @Volatile private var devices: List<DeviceEntity> = emptyList()
    @Volatile private var dao: OrvixDao? = null
    private var started = false

    // অ্যাপ থেকে চাপার পর ৩ সেকেন্ড ওই Relay-র পুরোনো খবর উপেক্ষা
    fun markToggled(relayId: Long) {
        toggled[relayId] = System.currentTimeMillis()
    }

    fun init(context: Context) {
        if (started) return
        started = true
        val ctx = context.applicationContext
        val d = OrvixDatabase.get(ctx).dao()
        dao = d
        try {
            val wifi = ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lock = wifi.createMulticastLock("orvix-udp")
            lock.setReferenceCounted(false)
            lock.acquire()
        } catch (_: Exception) {
        }
        scope.launch { d.observeDevices().collect { devices = it } }
        scope.launch {
            while (true) {
                try {
                    DatagramSocket(null).use { s ->
                        s.reuseAddress = true
                        s.broadcast = true
                        s.bind(InetSocketAddress(PORT))
                        val buf = ByteArray(512)
                        while (true) {
                            val p = DatagramPacket(buf, buf.size)
                            s.receive(p)
                            val ip = p.address.hostAddress ?: continue
                            val text = String(p.data, 0, p.length).trim()
                            for (dev in devices) {
                                if (dev.host.trim() == ip) apply(dev, text)
                            }
                        }
                    }
                } catch (_: Exception) {
                }
                delay(3000)
            }
        }
    }

    // Check message-এর উত্তর থেকেও একই নিয়মে
    fun applyText(dev: DeviceEntity, text: String) {
        scope.launch { apply(dev, text) }
    }

    private suspend fun apply(dev: DeviceEntity, text: String) {
        val prefix = dev.statusPrefix
        if (prefix.isBlank() || !text.startsWith(prefix)) return
        val bits = text.removePrefix(prefix).filter { it == '0' || it == '1' }
        if (bits.isEmpty()) return
        val d = dao ?: return
        val mine = d.observeRelays().first().filter { it.deviceId == dev.id }.sortedBy { it.id }
        val now = System.currentTimeMillis()
        mine.forEachIndexed { i, r ->
            if (i >= bits.length) return@forEachIndexed
            val want = bits[i] == '1'
            val last = toggled[r.id] ?: 0L
            if (r.isOn != want && now - last > IGNORE_MS) {
                d.updateRelay(r.copy(isOn = want))
            }
        }
    }
}
