package com.orvix.smarthome

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.sara.plugin.ISaraPlugin
import com.sara.plugin.ISaraPluginCallback
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

class SaraPluginService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    override fun onCreate() {
        super.onCreate()
        MqttManager.init(applicationContext)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private val binder = object : ISaraPlugin.Stub() {
        override fun getInfo(): String =
            """{"name":"ORVIX room control","version":"1.0"}"""

        override fun getCapabilities(): String = """
        {"commands":[
          {"name":"list_relays","description":"List rooms, devices and relays with last known state"},
          {"name":"set_relay","description":"Turn one relay on or off by its name. Use list_relays first if unsure",
           "parameters":{"type":"OBJECT","properties":{
             "name":{"type":"STRING","description":"relay name"},
             "state":{"type":"STRING","description":"on or off"},
             "room":{"type":"STRING","description":"room name, optional"},
             "device":{"type":"STRING","description":"device name, optional"}},
             "required":["name","state"]}},
          {"name":"set_all_relays","description":"Turn every relay on or off",
           "parameters":{"type":"OBJECT","properties":{
             "state":{"type":"STRING","description":"on or off"}},
             "required":["state"]}}
        ]}
        """.trimIndent()

        override fun execute(
            requestId: String?,
            command: String?,
            paramsJson: String?,
            callback: ISaraPluginCallback?
        ) {
            scope.launch {
                val res = try {
                    withTimeoutOrNull(13000L) {
                        lock.withLock {
                            handle(command.orEmpty(), JSONObject(paramsJson ?: "{}"))
                        }
                    } ?: (false to "Timed out. Some commands may have been sent.")
                } catch (e: Exception) {
                    false to "Error: ${e.message}"
                }
                runCatching { callback?.onResult(requestId.orEmpty(), res.first, res.second) }
            }
        }
    }

    private suspend fun handle(command: String, p: JSONObject): Pair<Boolean, String> {
        val dao = OrvixDatabase.get(applicationContext).dao()
        val rooms = dao.observeRooms().first()
        val devices = dao.observeDevices().first()
        val relays = dao.observeRelays().first()

        fun device(r: RelayEntity) = devices.firstOrNull { it.id == r.deviceId }
        fun room(r: RelayEntity) = rooms.firstOrNull { it.id == device(r)?.roomId }?.name.orEmpty()
        fun label(r: RelayEntity) = "${room(r)} / ${device(r)?.name} / ${r.name}"
        val all = relays.joinToString("; ") { "${label(it)}: ${if (it.isOn) "on" else "off"}" }

        if (command == "list_relays") return true to all.ifBlank { "No relays added." }

        val on = when (p.optString("state").trim().lowercase()) {
            "on" -> true
            "off" -> false
            else -> return false to "State must be on or off."
        }

        val targets = when (command) {
            "set_all_relays" -> relays
            "set_relay" -> {
                val name = p.optString("name").trim()
                var m = relays.filter { r ->
                    r.name.equals(name, true) ||
                        r.alias.split(",").any { it.trim().equals(name, true) }
                }
                if (m.isEmpty()) m = relays.filter { it.icon.equals(name, true) }
                val rm = p.optString("room").trim()
                if (rm.isNotEmpty()) m = m.filter { room(it).equals(rm, true) }
                val dv = p.optString("device").trim()
                if (dv.isNotEmpty()) m = m.filter { device(it)?.name.equals(dv, true) }
                if (m.isEmpty()) return false to "Not found. Available: $all"
                if (m.size > 1) return false to
                    "Several match, ask which one: ${m.joinToString("; ") { label(it) }}"
                m
            }
            else -> return false to "Unknown command: $command"
        }
        if (targets.isEmpty()) return false to "No relays added."

        val results = coroutineScope {
            targets.groupBy { it.deviceId }.map { (id, list) ->
                async {
                    val d = devices.firstOrNull { it.id == id }
                        ?: return@async list.map { false to "${it.name}: no device" }
                    if (d.type.equals("MQTT", true)) {
                        withTimeoutOrNull(8000L) { MqttManager.detail.first { it[d.id] == "" } }
                    }
                    list.map { r ->
                        runRelayCmd(d, r, on) { dao.updateRelay(it) }
                        val text = when (CmdStatus.map.value[r.id]) {
                            "OK" -> "device replied"
                            "SENT" -> "command sent, not confirmed"
                            "NOTCONN" -> "MQTT not connected"
                            "NOMSG" -> "message or topic not set"
                            else -> "failed"
                        }
                        val ok = CmdStatus.map.value[r.id] in listOf("OK", "SENT")
                        ok to "${label(r)} ${if (on) "on" else "off"}: $text"
                    }
                }
            }.awaitAll().flatten()
        }
        return results.all { it.first } to results.joinToString("; ") { it.second }
    }
}
