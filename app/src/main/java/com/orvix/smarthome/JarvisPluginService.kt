package com.orvix.smarthome

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import com.example.aidl.IJarvisHub
import com.example.aidl.IJarvisPlugin
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

private const val JARVIS_PKG = "com.aistudio.openjarvis.kqvzmp"
private const val JARVIS_ACTION = "com.example.action.JARVIS_HUB"
private const val JARVIS_CERT = "AAAAC19EC916DCB909B9C168D6515E15DCB62F66DD5A2A15B0B40F4D0E5814BA"

private data class JCmd(val relayId: Long, val on: Boolean, val desc: String)

class JarvisPluginService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var hub: IJarvisHub? = null
    private var bound = false

    override fun onCreate() {
        super.onCreate()
        MqttManager.init(applicationContext)
        StatusListener.init(applicationContext)
        connect()
        watchNames()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = plugin

    override fun onDestroy() {
        runCatching { hub?.unregisterPlugin(plugin) }
        scope.cancel()
        unbind()
        super.onDestroy()
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (certOf(JARVIS_PKG) != JARVIS_CERT) { unbind(); return }
            val remote = IJarvisHub.Stub.asInterface(service) ?: return retry()
            hub = remote
            scope.launch { runCatching { remote.registerPlugin(plugin) } }
        }
        override fun onServiceDisconnected(name: ComponentName?) = retry()
        override fun onBindingDied(name: ComponentName?) = retry()
        override fun onNullBinding(name: ComponentName?) = retry()
    }

    private fun connect() {
        val i = Intent(JARVIS_ACTION).setPackage(JARVIS_PKG)
        bound = runCatching { bindService(i, connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) retry()
    }

    private fun unbind() {
        hub = null
        bound = false
        runCatching { unbindService(connection) }
    }

    private fun retry() {
        unbind()
        scope.launch(Dispatchers.Main) {
            delay(10000L)
            if (!bound) connect()
        }
    }

    private fun watchNames() {
        val dao = OrvixDatabase.get(applicationContext).dao()
        scope.launch {
            combine(dao.observeRooms(), dao.observeDevices(), dao.observeRelays()) { r, d, l ->
                r.map { it.name }.toString() +
                    d.map { "${it.name}:${it.roomId}" } +
                    l.map { "${it.name}:${it.alias}:${it.deviceId}" }
            }.distinctUntilChanged().drop(1).collect {
                runCatching {
                    hub?.unregisterPlugin(plugin)
                    hub?.registerPlugin(plugin)
                }
            }
        }
    }

    private suspend fun commands(): Map<String, JCmd> {
        val dao = OrvixDatabase.get(applicationContext).dao()
        val rooms = dao.observeRooms().first()
        val devices = dao.observeDevices().first()
        val relays = dao.observeRelays().first()
        fun slug(s: String) = s.trim().lowercase().replace(Regex("\\s+"), "_")
        val count = relays.groupingBy { slug(it.name) }.eachCount()
        val used = mutableSetOf<String>()
        val out = linkedMapOf<String, JCmd>()
        for (r in relays) {
            val d = devices.firstOrNull { it.id == r.deviceId } ?: continue
            val room = rooms.firstOrNull { it.id == d.roomId }?.name.orEmpty()
            var key = slug(r.name)
            if ((count[key] ?: 0) > 1) key += "_" + slug(d.name)
            if (!used.add(key)) key += "_" + r.id
            val info = "${r.name} (room $room, device ${d.name}). Also called: ${r.alias.ifBlank { r.icon }}"
            out["${key}_on"] = JCmd(r.id, true, "Turn ON $info")
            out["${key}_off"] = JCmd(r.id, false, "Turn OFF $info")
        }
        return out
    }

    private suspend fun run(name: String): Pair<Boolean, String> {
        val cmd = commands()[name] ?: return false to "Unknown command: $name"
        val dao = OrvixDatabase.get(applicationContext).dao()
        val r = dao.observeRelays().first().firstOrNull { it.id == cmd.relayId }
            ?: return false to "Relay not found"
        val d = dao.observeDevices().first().firstOrNull { it.id == r.deviceId }
            ?: return false to "Device not found"
        if (d.type.equals("MQTT", true)) {
            withTimeoutOrNull(4000L) { MqttManager.detail.first { it[d.id] == "" } }
        }
        runRelayCmd(d, r, cmd.on) { dao.updateRelay(it) }
        val word = if (cmd.on) "on" else "off"
        return when (CmdStatus.map.value[r.id]) {
            "OK" -> true to "${r.name} $word: device replied"
            "SENT" -> true to "${r.name} $word: sent, not confirmed"
            "NOTCONN" -> false to "${r.name}: MQTT not connected"
            "NOMSG" -> false to "${r.name}: message or topic not set"
            else -> false to "${r.name}: failed"
        }
    }

    private val plugin = object : IJarvisPlugin.Stub() {
        override fun getAppName(): String {
            checkCaller()
            return "ORVIX room control"
        }

        override fun getCommandsJson(): String {
            checkCaller()
            return runBlocking {
                val list = JSONArray()
                commands().forEach { (name, c) ->
                    list.put(JSONObject().put("name", name)
                        .put("description", c.desc).put("argsHint", "none"))
                }
                list.toString()
            }
        }

        override fun executeCommand(command: String?, argsJson: String?): String {
            checkCaller()
            val res = runBlocking {
                withTimeoutOrNull(7000L) { run(command.orEmpty().trim()) }
                    ?: (false to "Timed out. The command may have been sent.")
            }
            return JSONObject().put("status", if (res.first) "ok" else "error")
                .put("message", res.second).toString()
        }
    }

    private fun checkCaller() {
        val pkgs = packageManager.getPackagesForUid(Binder.getCallingUid())
        if (pkgs == null || pkgs.size != 1 || pkgs[0] != JARVIS_PKG || certOf(JARVIS_PKG) != JARVIS_CERT) {
            throw SecurityException("Not OpenJarvis")
        }
    }

    @Suppress("DEPRECATION")
    private fun certOf(pkg: String): String? = runCatching {
        val certs = if (Build.VERSION.SDK_INT >= 28) {
            val s = packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!
            if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory
        } else {
            packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures!!
        }
        certs.map { c ->
            MessageDigest.getInstance("SHA-256").digest(c.toByteArray())
                .joinToString("") { "%02X".format(it) }
        }.sorted().joinToString(":")
    }.getOrNull()
}
