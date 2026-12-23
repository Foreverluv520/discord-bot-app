package com.example.discordbot

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class BotService : Service() {

    companion object {
        var instance: BotService? = null
        val isRunning = MutableStateFlow(false)
        val botName = MutableStateFlow("")
        val logText = MutableStateFlow("準備就緒。\n")
        private val logList = mutableListOf<String>()

        fun appendLog(msg: String) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            synchronized(logList) {
                logList.add("[$time] $msg")
                if (logList.size > 100) logList.removeAt(0)
                logText.value = logList.joinToString("\n")
            }
        }

        fun clearLogs() {
            synchronized(logList) {
                logList.clear()
                logText.value = ""
            }
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var wakeLock: PowerManager.WakeLock? = null
    private var client: OkHttpClient? = null
    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var lastSequence: Int? = null
    private var shouldRun = false

    private var botToken = ""
    private var proxyType = "NONE"
    private var proxyHost = ""
    private var proxyPort = 0

    private var api: DiscordApi? = null
    private var giveawayManager: GiveawayManager? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DiscordBot::WakeLock")
        wakeLock?.acquire()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
        botToken = intent?.getStringExtra("TOKEN") ?: prefs.getString("token", "") ?: ""
        proxyType = intent?.getStringExtra("PROXY_TYPE") ?: prefs.getString("proxy_type", "NONE") ?: "NONE"
        proxyHost = intent?.getStringExtra("PROXY_HOST") ?: prefs.getString("proxy_host", "") ?: ""
        proxyPort = intent?.getIntExtra("PROXY_PORT", 0) ?: (prefs.getString("proxy_port", "0")?.toIntOrNull() ?: 0)

        if (botToken.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundNotification()
        shouldRun = true
        isRunning.value = true
        initClientAndManagers()
        connectGateway()
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "discord_bot_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, "千羽運行狀態", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("千羽 運行中")
            .setContentText("已啟用斷線自動重連與防休眠")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pi)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(1, notification)
        }
    }

    private fun initClientAndManagers() {
        if (client != null) return
        val builder = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .readTimeout(0, TimeUnit.MILLISECONDS)
        if (proxyType != "NONE" && proxyHost.isNotEmpty() && proxyPort > 0) {
            val type = if (proxyType == "SOCKS") Proxy.Type.SOCKS else Proxy.Type.HTTP
            builder.proxy(Proxy(type, InetSocketAddress(proxyHost, proxyPort)))
            appendLog("已啟用 $proxyType 代理：$proxyHost:$proxyPort")
        }
        val c = builder.build()
        client = c
        val dApi = DiscordApi(c, botToken, serviceScope) { appendLog(it) }
        val gm = GiveawayManager(this, serviceScope, dApi) { appendLog(it) }
        dApi.giveawayManager = gm
        api = dApi
        giveawayManager = gm
    }

    private fun connectGateway() {
        if (!shouldRun) return
        val c = client ?: return
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        webSocket?.cancel()

        appendLog("正在連線 Discord Gateway...")
        val request = Request.Builder().url("wss://gateway.discord.gg/?v=10&encoding=json").build()
        webSocket = c.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                appendLog("WebSocket 已連線，等待驗證...")
            }
            override fun onMessage(ws: WebSocket, text: String) {
                handleGatewayMessage(ws, text)
            }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                appendLog("⚠️ 連線中斷：${t.message}")
                scheduleReconnect()
            }
            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                appendLog("連線已關閉 ($code)：$reason")
                if (code == 4004 || code in 4010..4014) {
                    appendLog("❌ Token 無效或權限意圖未開啟，停止重連。")
                    shouldRun = false
                    stopSelf()
                } else {
                    scheduleReconnect()
                }
            }
        })
    }

    private fun scheduleReconnect() {
        heartbeatJob?.cancel()
        botName.value = ""
        if (!shouldRun || reconnectJob?.isActive == true) return
        reconnectJob = serviceScope.launch {
            appendLog("🔄 5 秒後自動重連...")
            delay(5000)
            if (shouldRun) connectGateway()
        }
    }

    private fun handleGatewayMessage(ws: WebSocket, text: String) {
        val json = JSONObject(text)
        val op = json.optInt("op", -1)
        if (!json.isNull("s")) lastSequence = json.optInt("s")

        when (op) {
            10 -> {
                val interval = json.getJSONObject("d").getLong("heartbeat_interval")
                startHeartbeat(ws, interval)
                sendIdentify(ws)
            }
            1 -> sendHeartbeat(ws)
            7, 9 -> {
                appendLog("🔄 收到伺服器要求重連 (op=$op)...")
                ws.close(1000, "Reconnect requested")
            }
            0 -> {
                val eventType = json.optString("t")
                val data = json.optJSONObject("d") ?: return
                when (eventType) {
                    "READY" -> {
                        val user = data.getJSONObject("user")
                        val username = user.getString("username")
                        val uid = user.getString("id")
                        val aid = data.optJSONObject("application")?.optString("id") ?: uid
                        val avatar = user.optString("avatar", "")
                        api?.botUserId = uid
                        api?.botAppId = aid
                        api?.botDisplayName = username
                        api?.botAvatarUrl = if (avatar.isNotEmpty()) "https://cdn.discordapp.com/avatars/$uid/$avatar.png" else ""
                        botName.value = username
                        appendLog("✅ 成功上線！機器人：$username")
                        giveawayManager?.resumePendingTimers()
                    }
                    "MESSAGE_CREATE" -> handleMessageCreate(data)
                    "INTERACTION_CREATE" -> api?.handleInteraction(data)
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
        ws.send(JSONObject().put("op", 1).put("d", lastSequence ?: JSONObject.NULL).toString())
    }

    private fun buildPresenceJson(): JSONObject {
        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
        val status = prefs.getString("presence_status", "online") ?: "online"
        val actType = prefs.getInt("activity_type", -1)
        val actText = prefs.getString("activity_text", "") ?: ""
        val activities = JSONArray()
        if (actType >= 0 && actText.isNotEmpty()) {
            activities.put(JSONObject().put("name", actText).put("type", actType))
        }
        return JSONObject()
            .put("since", JSONObject.NULL)
            .put("activities", activities)
            .put("status", status)
            .put("afk", false)
    }

    private fun sendIdentify(ws: WebSocket) {
        val props = JSONObject().put("os", "android").put("browser", "android_bot").put("device", "android_bot")
        val d = JSONObject()
            .put("token", botToken)
            .put("intents", 37377)
            .put("properties", props)
            .put("presence", buildPresenceJson())
        ws.send(JSONObject().put("op", 2).put("d", d).toString())
    }

    fun updatePresence(status: String, actType: Int, actText: String) {
        val payload = JSONObject().put("op", 3).put("d", buildPresenceJson()).toString()
        webSocket?.send(payload)
        appendLog("🟢 已更新狀態：$status" + if (actType >= 0 && actText.isNotEmpty()) " ($actText)" else "")
    }

    fun updateBotName(name: String) {
        api?.updateProfile(name, null) { newName, _ ->
            if (newName.isNotEmpty()) botName.value = newName
        }
    }

    fun updateBotAvatar(dataUri: String) {
        api?.updateProfile(null, dataUri) { _, _ -> }
    }

    private fun handleMessageCreate(data: JSONObject) {
        val author = data.optJSONObject("author") ?: return
        if (author.optBoolean("bot", false)) return
        val userId = author.optString("id", "")
        val username = author.optString("username", "未知用戶")
        val content = data.optString("content", "").trim()
        val channelId = data.optString("channel_id", "")
        appendLog("💬 [$username]: $content")

        when {
            content == "!ping" -> sendDiscordMessage(channelId, "Pong! 我正在 Android 手機上運行中 📱")
            content == "早安" -> sendDiscordMessage(channelId, "早安呀 $username！")
            content.startsWith("!抽獎 ") -> {
                val parts = content.split(" ", limit = 3)
                if (parts.size == 3) {
                    val t = parts[1].lowercase()
                    val ms = when {
                        t.endsWith("s") -> (t.dropLast(1).toLongOrNull() ?: 0L) * 1000L
                        t.endsWith("m") -> (t.dropLast(1).toLongOrNull() ?: 0L) * 60_000L
                        t.endsWith("h") -> (t.dropLast(1).toLongOrNull() ?: 0L) * 3_600_000L
                        else -> (t.toLongOrNull() ?: 0L) * 60_000L
                    }
                    if (ms > 0) giveawayManager?.create(channelId, parts[2], "", ms, 1, userId)
                    else sendDiscordMessage(channelId, "格式範例：`!抽獎 5m Discord Nitro`")
                }
            }
        }
    }

    fun sendDiscordMessage(channelId: String, message: String) {
        api?.sendMessage(channelId, message)
    }

    fun createGiveaway(channelId: String, prize: String, description: String, durationMs: Long, winnerCount: Int) {
        giveawayManager?.create(channelId, prize, description, durationMs, winnerCount)
    }

    fun sendTicketPanel(channelId: String, title: String, supportRoleId: String) {
        api?.sendTicketPanel(channelId, title, supportRoleId)
    }

    fun sendRolePanel(channelId: String, title: String, roles: List<Pair<String, String>>) {
        api?.sendRolePanel(channelId, title, roles)
    }

    override fun onDestroy() {
        shouldRun = false
        instance = null
        api = null
        isRunning.value = false
        botName.value = ""
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        webSocket?.close(1000, "Service stopped")
        serviceScope.cancel()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        appendLog("機器人已停止。")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
