package com.lighttowers.ble.webhook

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.lighttowers.ble.MainActivity
import com.lighttowers.ble.ble.LightTowersController
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

class WebhookService : Service() {

    companion object {
        const val ACTION_START = "com.lighttowers.ble.webhook.START"
        const val ACTION_STOP = "com.lighttowers.ble.webhook.STOP"
        private const val CHANNEL_ID = "light_towers_webhook_channel"
        private const val NOTIF_ID = 4041

        fun start(context: Context) {
            val intent = Intent(context, WebhookService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, WebhookService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private lateinit var controller: LightTowersController
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    @Volatile
    private var isRunning = false

    override fun onCreate() {
        super.onCreate()
        controller = LightTowersController.getInstance(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServer()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val port = controller.webhookPort.value
        startForeground(NOTIF_ID, buildNotification(port))
        startServer(port)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopServer()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun startServer(port: Int) {
        if (isRunning && serverSocket?.localPort == port) return
        stopServer()
        isRunning = true

        executor.execute {
            try {
                val socket = ServerSocket(port)
                socket.reuseAddress = true
                serverSocket = socket
                controller.setWebhookRunningState(true)
                controller.logWebhookRequest("SYS", "Start serwera :$port", "200 OK")

                while (isRunning && !socket.isClosed) {
                    val client = socket.accept()
                    executor.execute { handleClient(client) }
                }
            } catch (e: Exception) {
                if (isRunning) {
                    controller.logWebhookRequest("ERR", "Port $port", e.message ?: "Błąd")
                }
            } finally {
                controller.setWebhookRunningState(false)
            }
        }
    }

    private fun stopServer() {
        isRunning = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        controller.setWebhookRunningState(false)
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            try {
                sock.soTimeout = 5000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return

                val method = parts[0].uppercase()
                val fullTarget = parts[1]

                val headers = mutableMapOf<String, String>()
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    if (line.isNullOrEmpty()) break
                    val idx = line!!.indexOf(':')
                    if (idx > 0) {
                        val key = line!!.substring(0, idx).trim().lowercase()
                        val value = line!!.substring(idx + 1).trim()
                        headers[key] = value
                    }
                }

                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                val body = if (contentLength > 0 && contentLength <= 65536) {
                    val chars = CharArray(contentLength)
                    var totalRead = 0
                    while (totalRead < contentLength) {
                        val read = reader.read(chars, totalRead, contentLength - totalRead)
                        if (read <= 0) break
                        totalRead += read
                    }
                    String(chars, 0, totalRead)
                } else {
                    ""
                }

                val (statusCode, jsonResponse) = processWebhook(method, fullTarget, headers, body)
                controller.logWebhookRequest(method, fullTarget, statusCode)

                val writer = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
                val responseBytes = jsonResponse.toByteArray(Charsets.UTF_8)
                writer.write("HTTP/1.1 $statusCode\r\n")
                writer.write("Content-Type: application/json; charset=utf-8\r\n")
                writer.write("Access-Control-Allow-Origin: *\r\n")
                writer.write("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
                writer.write("Access-Control-Allow-Headers: Content-Type, Authorization, X-Auth-Token\r\n")
                writer.write("Content-Length: ${responseBytes.size}\r\n")
                writer.write("Connection: close\r\n\r\n")
                writer.write(jsonResponse)
                writer.flush()
            } catch (_: Exception) {
            }
        }
    }

    private fun processWebhook(
        method: String,
        fullTarget: String,
        headers: Map<String, String>,
        body: String
    ): Pair<String, String> {
        if (method == "OPTIONS") {
            return "204 No Content" to ""
        }

        val splitIdx = fullTarget.indexOf('?')
        val path = if (splitIdx >= 0) fullTarget.substring(0, splitIdx) else fullTarget
        val queryParams = parseQuery(if (splitIdx >= 0) fullTarget.substring(splitIdx + 1) else "")

        val jsonBody = try {
            if (body.trim().startsWith("{")) JSONObject(body) else null
        } catch (_: Exception) {
            null
        }

        val expectedToken = controller.webhookToken.value
        if (expectedToken.isNotEmpty()) {
            val provided = headers["x-auth-token"]
                ?: headers["authorization"]?.removePrefix("Bearer ")?.trim()
                ?: queryParams["token"]
                ?: jsonBody?.optString("token", "")
            if (provided != expectedToken) {
                return "401 Unauthorized" to """{"ok":false,"error":"Invalid token"}"""
            }
        }

        val targetParam = (queryParams["target"] ?: jsonBody?.optString("target", ""))?.trim()
        val resolvedTarget: String? = if (!targetParam.isNullOrEmpty() && !targetParam.equals("all", true)) {
            controller.connectedDevices.value.firstOrNull {
                it.address.equals(targetParam, true) || it.displayName.equals(targetParam, true)
            }?.address ?: targetParam
        } else {
            null
        }

        if (controller.connectedDevices.value.isEmpty()) {
            controller.connectSavedAutoDevices()
        }

        when {
            path == "/status" || path == "/health" -> {
                val s = controller.state.value
                val count = controller.connectedDevices.value.size
                return "200 OK" to """{"ok":true,"connected":$count,"power":${s.isPowerOn},"r":${s.red},"g":${s.green},"b":${s.blue},"brightness":${s.brightness}}"""
            }

            path == "/power" -> {
                val stateStr = (queryParams["state"] ?: jsonBody?.optString("state") ?: "toggle").lowercase()
                val nextPower = when (stateStr) {
                    "on", "true", "1" -> true
                    "off", "false", "0" -> false
                    else -> !controller.state.value.isPowerOn
                }
                controller.setPower(nextPower, resolvedTarget)
                return "200 OK" to """{"ok":true,"power":$nextPower}"""
            }

            path == "/color" -> {
                val hex = queryParams["hex"] ?: jsonBody?.optString("hex")
                val r = queryParams["r"]?.toIntOrNull() ?: jsonBody?.optInt("r", -1)?.takeIf { it >= 0 }
                val g = queryParams["g"]?.toIntOrNull() ?: jsonBody?.optInt("g", -1)?.takeIf { it >= 0 }
                val b = queryParams["b"]?.toIntOrNull() ?: jsonBody?.optInt("b", -1)?.takeIf { it >= 0 }
                val brightness = queryParams["brightness"]?.toIntOrNull()
                    ?: jsonBody?.optInt("brightness", -1)?.takeIf { it > 0 }

                if (!hex.isNullOrBlank()) {
                    if (!controller.applyHexColor(hex, resolvedTarget)) {
                        return "400 Bad Request" to """{"ok":false,"error":"Invalid hex"}"""
                    }
                } else if (r != null && g != null && b != null) {
                    controller.setRgb(r, g, b, forceImmediate = true, overrideTarget = resolvedTarget)
                } else {
                    return "400 Bad Request" to """{"ok":false,"error":"Provide hex or r,g,b"}"""
                }

                if (brightness != null) {
                    controller.setBrightness(brightness, forceImmediate = true, overrideTarget = resolvedTarget)
                }
                return "200 OK" to """{"ok":true,"action":"color"}"""
            }

            path == "/brightness" -> {
                val lvl = queryParams["level"]?.toIntOrNull()
                    ?: queryParams["value"]?.toIntOrNull()
                    ?: jsonBody?.optInt("brightness", -1)?.takeIf { it > 0 }
                    ?: return "400 Bad Request" to """{"ok":false,"error":"Provide level (1-150)"}"""
                controller.setBrightness(lvl, forceImmediate = true, overrideTarget = resolvedTarget)
                return "200 OK" to """{"ok":true,"brightness":$lvl}"""
            }

            path == "/effect" -> {
                val id = queryParams["id"]?.toIntOrNull()
                    ?: jsonBody?.optInt("effect", -1)?.takeIf { it > 0 }
                    ?: return "400 Bad Request" to """{"ok":false,"error":"Provide effect id (1-12)"}"""
                val speed = queryParams["speed"]?.toIntOrNull()
                    ?: jsonBody?.optInt("speed", -1)?.takeIf { it > 0 }
                if (!controller.setEffectById(id, resolvedTarget)) {
                    return "404 Not Found" to """{"ok":false,"error":"Unknown effect id"}"""
                }
                if (speed != null) {
                    controller.setSpeed(speed, forceImmediate = true, overrideTarget = resolvedTarget)

                }
                return "200 OK" to """{"ok":true,"effect":$id}"""
            }

            path == "/webhook" || path == "/" -> {
                var handled = false

                val powerVal = queryParams["power"] ?: queryParams["state"] ?: jsonBody?.optString("power", "")
                if (!powerVal.isNullOrBlank()) {
                    val on = powerVal.equals("on", true) || powerVal == "1" || powerVal.equals("true", true)
                    controller.setPower(on, resolvedTarget)
                    handled = true
                }

                val hexVal = queryParams["hex"] ?: jsonBody?.optString("hex", "")
                if (!hexVal.isNullOrBlank()) {
                    controller.applyHexColor(hexVal, resolvedTarget)
                    handled = true
                } else if (jsonBody != null && jsonBody.has("r") && jsonBody.has("g") && jsonBody.has("b")) {
                    controller.setRgb(
                        jsonBody.getInt("r"),
                        jsonBody.getInt("g"),
                        jsonBody.getInt("b"),
                        forceImmediate = true,
                        overrideTarget = resolvedTarget
                    )
                    handled = true
                }

                val brightVal = queryParams["brightness"]?.toIntOrNull()
                    ?: if (jsonBody?.has("brightness") == true) jsonBody.getInt("brightness") else null
                if (brightVal != null) {
                    controller.setBrightness(brightVal, forceImmediate = true, overrideTarget = resolvedTarget)
                    handled = true
                }

                val effVal = queryParams["effect"]?.toIntOrNull()
                    ?: if (jsonBody?.has("effect") == true) jsonBody.getInt("effect") else null
                if (effVal != null) {
                    controller.setEffectById(effVal, resolvedTarget)
                    handled = true
                }

                if (!handled) {
                    val s = controller.state.value
                    return "200 OK" to """{"ok":true,"message":"LightTowersBLE Webhook Ready","power":${s.isPowerOn},"brightness":${s.brightness}}"""
                }
                return "200 OK" to """{"ok":true}"""
            }

            else -> {
                return "404 Not Found" to """{"ok":false,"error":"Unknown endpoint: $path"}"""
            }
        }
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val map = mutableMapOf<String, String>()
        for (pair in raw.split("&")) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "SmartThings Webhook Server",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Nasłuch komend SmartThings dla barów LED"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(port: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Light Towers BLE — SmartThings Webhook")
            .setContentText("Nasłuchuje na porcie $port (Wi-Fi LAN)")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pendingOpen)
            .setOngoing(true)
            .build()
    }
}
