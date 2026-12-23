package com.example.discordbot

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class BotService : Service() {

    companion object {
        val isRunning = MutableStateFlow(false)
        val logText = MutableStateFlow("準備就緒。\n")
        private val logList = mutableListOf<String>()

        fun appendLog(msg: String) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            synchronized(logList) {
                logList.add("[$time] $msg")
                if (logList.size > 80) logList.removeAt(0)
                logText.value = logList.joinToString("\n")
            }
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var client: OkHttpClient? = null
    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var lastSequence: Int? = null
    private var botToken: String = ""

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        botToken = intent?.getStringExtra("TOKEN") ?: ""
        val proxyType = intent?.getStringExtra("PROXY_TYPE") ?: "NONE"
        val proxyHost = intent?.getStringExtra("PROXY_HOST") ?: ""
        val proxyPort = intent?.getIntExtra("PROXY_PORT", 0) ?: 0

        startForegroundNotification()
        isRunning.value = true
        appendLog("正在連線 Discord Gateway...")

        startBot(proxyType, proxyHost, proxyPort)
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "discord_bot_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Discord Bot 運行狀態", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Discord Bot 運行中")
            .setContentText("點擊回到控制台查看日誌")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(1, notification)
        }
    }

    private fun startBot(proxyType: String, proxyHost: String, proxyPort: Int) {
        val builder = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)

        if (proxyType != "NONE" && proxyHost.isNotEmpty() && proxyPort > 0) {
            val type = if (proxyType == "SOCKS") Proxy.Type.SOCKS else Proxy.Type.HTTP
            builder.proxy(Proxy(type, InetSocketAddress(proxyHost, proxyPort)))
            appendLog("已啟用 $proxyType 代理：$proxyHost:$proxyPort")
        }

        client = builder.build()
        val request = Request.Builder()
            .url("wss://gateway.discord.gg/?v=10&encoding=json")
            .build()

        webSocket = client?.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                appendLog("WebSocket 已連線，等待驗證...")
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleGatewayMessage(ws, text)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                appendLog("❌ 連線失敗：${t.message}")
                stopSelf()
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                appendLog("連線已關閉 ($code)：$reason")
                stopSelf()
            }
        })
    }

    private fun handleGatewayMessage(ws: WebSocket, text: String) {
        val json = JSONObject(text)
        val op = json.optInt("op", -1)
        if (!json.isNull("s")) lastSequence = json.optInt("s")

        when (op) {
            10 -> { // Hello：啟動心跳並傳送身分驗證
                val interval = json.getJSONObject("d").getLong("heartbeat_interval")
                startHeartbeat(ws, interval)
                sendIdentify(ws)
            }
            1 -> sendHeartbeat(ws)
            0 -> { // Dispatch 事件
                val eventType = json.optString("t")
                val data = json.optJSONObject("d") ?: return
                if (eventType == "READY") {
                    val username = data.getJSONObject("user").getString("username")
                    appendLog("✅ 成功上線！機器人：$username")
                } else if (eventType == "MESSAGE_CREATE") {
                    handleMessageCreate(data)
                }
            }
        }
    }

    private fun startHeartbeat(ws: WebSocket, intervalMs: Long) {
        heartbeatJob?.cancel()
        heartbeatJob = serviceScope.launch {
            while (isActive) {
                delay(intervalMs)
                sendHeartbeat(ws)
            }
        }
    }

    private fun sendHeartbeat(ws: WebSocket) {
        val payload = JSONObject().put("op", 1).put("d", lastSequence ?: JSONObject.NULL)
        ws.send(payload.toString())
    }

    private fun sendIdentify(ws: WebSocket) {
        // Intents: GUILDS(1) + GUILD_MESSAGES(512) + DIRECT_MESSAGES(4096) + MESSAGE_CONTENT(32768) = 37377
        val properties = JSONObject()
            .put("os", "android")
            .put("browser", "android_bot_app")
            .put("device", "android_bot_app")

        val d = JSONObject()
            .put("token", botToken)
            .put("intents", 37377)
            .put("properties", properties)

        val payload = JSONObject().put("op", 2).put("d", d)
        ws.send(payload.toString())
    }

    private fun handleMessageCreate(data: JSONObject) {
        val author = data.optJSONObject("author") ?: return
        if (author.optBoolean("bot", false)) return // 忽略機器人自己的訊息

        val username = author.optString("username", "未知用戶")
        val content = data.optString("content", "")
        val channelId = data.optString("channel_id", "")

        appendLog("💬 [$username]: $content")

        // ====== 在這裡自訂機器人的回覆規則 ======
        when (content.trim()) {
            "!ping" -> sendDiscordMessage(channelId, "Pong! 我正在 Android 手機上運行中 📱")
            "早安" -> sendDiscordMessage(channelId, "早安呀 $username！")
        }
    }

    private fun sendDiscordMessage(channelId: String, message: String) {
        serviceScope.launch {
            val bodyJson = JSONObject().put("content", message).toString()
            val body = bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("https://discord.com/api/v10/channels/$channelId/messages")
                .addHeader("Authorization", "Bot $botToken")
                .post(body)
                .build()
            try {
                client?.newCall(req)?.execute()?.use { resp ->
                    if (!resp.isSuccessful) {
                        appendLog("⚠️ 發送訊息失敗 (${resp.code})")
                    }
                }
            } catch (e: Exception) {
                appendLog("⚠️ 發送錯誤：${e.message}")
            }
        }
    }

    override fun onDestroy() {
        isRunning.value = false
        heartbeatJob?.cancel()
        webSocket?.close(1000, "Service stopped")
        serviceScope.cancel()
        appendLog("機器人已停止。")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
