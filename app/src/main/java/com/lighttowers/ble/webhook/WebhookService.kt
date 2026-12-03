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
            return "204 No
