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
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class Giveaway(
    val id: String,
    val channelId: String,
    var messageId: String?,
    val prize: String,
    val winnerCount: Int,
    val endTimeSec: Long,
    val participants: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
)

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
    private var client: OkHttpClient? = null
    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var lastSequence: Int? = null
    private var botToken: String = ""
    private var botUserId: String = ""
    private var botAppId: String = ""

    private val activeGiveaways = ConcurrentHashMap<String, Giveaway>()

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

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
            .setContentText("點擊回到控制台操作功能")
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
            10 -> {
                val interval = json.getJSONObject("d").getLong("heartbeat_interval")
                startHeartbeat(ws, interval)
                sendIdentify(ws)
            }
            1 -> sendHeartbeat(ws)
            0 -> {
                val eventType = json.optString("t")
                val data = json.optJSONObject("d") ?: return
                when (eventType) {
                    "READY" -> {
                        val user = data.getJSONObject("user")
                        val username = user.getString("username")
                        botUserId = user.getString("id")
                        botAppId = data.optJSONObject("application")?.optString("id") ?: botUserId
                        botName.value = username
                        appendLog("✅ 成功上線！機器人：$username")
                    }
                    "MESSAGE_CREATE" -> handleMessageCreate(data)
                    "INTERACTION_CREATE" -> handleInteractionCreate(data)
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
        val properties = JSONObject()
            .put("os", "android")
            .put("browser", "android_bot_app")
            .put("device", "android_bot_app")

        val d = JSONObject()
            .put("token", botToken)
            .put("intents", 37377)
            .put("properties", properties)

        ws.send(JSONObject().put("op", 2).put("d", d).toString())
    }

    // =====================================================
    // 文字指令監聽 (!ping, !抽獎 10m 獎品)
    // =====================================================
    private fun handleMessageCreate(data: JSONObject) {
        val author = data.optJSONObject("author") ?: return
        if (author.optBoolean("bot", false)) return

        val username = author.optString("username", "未知用戶")
        val content = data.optString("content", "").trim()
        val channelId = data.optString("channel_id", "")

        appendLog("💬 [$username]: $content")

        when {
            content == "!ping" -> sendDiscordMessage(channelId, "Pong! 我正在 Android 手機上運行中 📱")
            content == "早安" -> sendDiscordMessage(channelId, "早安呀 $username！")
            content.startsWith("!抽獎 ") -> {
                // 格式：!抽獎 10m 獎品名稱 或 !抽獎 30s 獎品名稱
                val parts = content.split(" ", limit = 3)
                if (parts.size == 3) {
                    val timeStr = parts[1].lowercase()
                    val durationMs = when {
                        timeStr.endsWith("s") -> (timeStr.dropLast(1).toLongOrNull() ?: 0L) * 1000L
                        timeStr.endsWith("m") -> (timeStr.dropLast(1).toLongOrNull() ?: 0L) * 60_000L
                        timeStr.endsWith("h") -> (timeStr.dropLast(1).toLongOrNull() ?: 0L) * 3_600_000L
                        else -> (timeStr.toLongOrNull() ?: 0L) * 60_000L
                    }
                    if (durationMs > 0) {
                        createGiveaway(channelId, parts[2], durationMs, 1)
                    } else {
                        sendDiscordMessage(channelId, "格式範例：`!抽獎 5m Discord Nitro`")
                    }
                }
            }
        }
    }

    // =====================================================
    // 按鈕互動監聽 (抽獎 / 開單 / 關閉工單 / 領身分組)
    // =====================================================
    private fun handleInteractionCreate(data: JSONObject) {
        if (data.optInt("type") != 3) return // 僅處理按鈕元件互動
        val interactionId = data.optString("id")
        val interactionToken = data.optString("token")
        val guildId = data.optString("guild_id")
        val channelId = data.optString("channel_id")
        val customId = data.optJSONObject("data")?.optString("custom_id") ?: return

        val member = data.optJSONObject("member")
        val userObj = member?.optJSONObject("user") ?: data.optJSONObject("user") ?: return
        val userId = userObj.optString("id")
        val username = userObj.optString("username", "user")

        serviceScope.launch {
            when {
                // 1. 參加抽獎
                customId.startsWith("giveaway_join:") -> {
                    val gid = customId.removePrefix("giveaway_join:")
                    val g = activeGiveaways[gid]
                    if (g == null) {
                        replyInteraction(interactionId, interactionToken, "❌ 這場抽獎已經結束囉！", true)
                    } else if (!g.participants.add(userId)) {
                        replyInteraction(
                            interactionId, interactionToken,
                            "✅ 你已經參加過「${g.prize}」抽獎了！（目前 ${g.participants.size} 人參加）", true
                        )
                    } else {
                        appendLog("🎁 $username 參加了抽獎「${g.prize}」")
                        replyInteraction(
                            interactionId, interactionToken,
                            "🎉 成功報名參加「${g.prize}」抽獎！（目前共有 ${g.participants.size} 人參加）", true
                        )
                    }
                }

                // 2. 建立工單 (開單)
                customId.startsWith("ticket_open:") -> {
                    val supportRoleId = customId.removePrefix("ticket_open:")
                    deferInteraction(interactionId, interactionToken, true)
                    createTicketChannel(interactionToken, guildId, userId, username, supportRoleId)
                }

                // 3. 關閉工單
                customId == "ticket_close" -> {
                    deferInteraction(interactionId, interactionToken, false)
                    editOriginalReply(interactionToken, "🔒 此工單將於 3 秒後關閉並刪除頻道...")
                    appendLog("🎫 $username 關閉了工單頻道 ($channelId)")
                    delay(3000)
                    deleteChannel(channelId)
                }

                // 4. 領取 / 移除身分組
                customId.startsWith("role_toggle:") -> {
                    val roleId = customId.removePrefix("role_toggle:")
                    deferInteraction(interactionId, interactionToken, true)
                    toggleMemberRole(interactionToken, guildId, userId, username, roleId, member)
                }
            }
        }
    }

    // =====================================================
    // 功能 1：發送純文字訊息
    // =====================================================
    fun sendDiscordMessage(channelId: String, message: String) {
        serviceScope.launch {
            val payload = JSONObject().put("content", message)
            postJson("https://discord.com/api/v10/channels/$channelId/messages", payload)
            appendLog("📤 已發送訊息到頻道 $channelId")
        }
    }

    // =====================================================
    // 功能 2：抽獎系統
    // =====================================================
    fun createGiveaway(channelId: String, prize: String, durationMs: Long, winnerCount: Int) {
        serviceScope.launch {
            val gid = UUID.randomUUID().toString().take(8)
            val endTimeSec = (System.currentTimeMillis() + durationMs) / 1000L
            val giveaway = Giveaway(gid, channelId, null, prize, winnerCount, endTimeSec)
            activeGiveaways[gid] = giveaway

            val embed = JSONObject()
                .put("title", "🎁 抽獎活動：$prize")
                .put("description", "點擊下方按鈕即可參加！\n🏆 得獎人數：$winnerCount 名\n⏰ 開獎時間：<t:$endTimeSec:R>")
                .put("color", 0x5865F2)

            val button = JSONObject()
                .put("type", 2)
                .put("style", 3) // 綠色按鈕
                .put("label", "🎉 參加抽獎")
                .put("custom_id", "giveaway_join:$gid")

            val row = JSONObject()
                .put("type", 1)
                .put("components", JSONArray().put(button))

            val payload = JSONObject()
                .put("embeds", JSONArray().put(embed))
                .put("components", JSONArray().put(row))

            val respStr = postJson("https://discord.com/api/v10/channels/$channelId/messages", payload)
            if (respStr != null) {
                giveaway.messageId = JSONObject(respStr).optString("id")
                appendLog("🎁 已發起抽獎「$prize」，將在 ${durationMs / 1000} 秒後開獎")
            }

            // 倒數開獎
            delay(durationMs)
            activeGiveaways.remove(gid)
            val joined = giveaway.participants.toList()
            val resultText = if (joined.isEmpty()) {
                "🎁 **【$prize】** 抽獎結束！可惜本次沒有人參加 😢"
            } else {
                val winners = joined.shuffled().take(winnerCount)
                val mentions = winners.joinToString(" ") { "<@$it>" }
                "🎊 恭喜 $mentions 抽中了 **【$prize】**！（共 ${joined.size} 人參加）"
            }
            postJson(
                "https://discord.com/api/v10/channels/$channelId/messages",
                JSONObject().put("content", resultText)
            )
            appendLog("🏆 抽獎「$prize」已開獎！參加人數：${joined.size}")

            // 將原本的抽獎按鈕設為停用
            giveaway.messageId?.let { mid ->
                val disabledBtn = button.put("disabled", true).put("label", "抽獎已結束")
                val endedEmbed = JSONObject()
                    .put("title", "🏆 抽獎已結束：$prize")
                    .put("description", "共有 ${joined.size} 人參加抽獎。")
                    .put("color", 0x99AAB5)
                val patchPayload = JSONObject()
                    .put("embeds", JSONArray().put(endedEmbed))
                    .put("components", JSONArray().put(JSONObject().put("type", 1).put("components", JSONArray().put(disabledBtn))))
                patchJson("https://discord.com/api/v10/channels/$channelId/messages/$mid", patchPayload)
            }
        }
    }

    // =====================================================
    // 功能 3：開單系統
    // =====================================================
    fun sendTicketPanel(channelId: String, title: String, supportRoleId: String) {
        serviceScope.launch {
            val embed = JSONObject()
                .put("title", title)
                .put("description", "需要協助或聯繫管理員嗎？\n請點擊下方按鈕建立專屬私密工單頻道。")
                .put("color", 0x00F5D4)

            val button = JSONObject()
                .put("type", 2)
                .put("style", 1)
                .put("label", "📩 建立工單 / 開單")
                .put("custom_id", "ticket_open:$supportRoleId")

            val payload = JSONObject()
                .put("embeds", JSONArray().put(embed))
                .put("components", JSONArray().put(JSONObject().put("type", 1).put("components", JSONArray().put(button))))

            postJson("https://discord.com/api/v10/channels/$channelId/messages", payload)
            appendLog("🎫 已發送開單面板到頻道 $channelId")
        }
    }

    private fun createTicketChannel(
        interactionToken: String,
        guildId: String,
        userId: String,
        username: String,
        supportRoleId: String
    ) {
        val safeName = username.lowercase().replace(Regex("[^a-z0-9_-]"), "").ifEmpty { userId.takeLast(4) }
        val overwrites = JSONArray()
            // @everyone 禁止查看 (VIEW_CHANNEL = 1024)
            .put(JSONObject().put("id", guildId).put("type", 0).put("allow", "0").put("deny", "1024"))
            // 開單者允許查看與發話 (1024 + 2048 + 65536 = 68608)
            .put(JSONObject().put("id", userId).put("type", 1).put("allow", "68608").put("deny", "0"))
            // 機器人自己允許查看與發話
            .put(JSONObject().put("id", botUserId).put("type", 1).put("allow", "68608").put("deny", "0"))

        if (supportRoleId.isNotEmpty()) {
            overwrites.put(
                JSONObject().put("id", supportRoleId).put("type", 0).put("allow", "68608").put("deny", "0")
            )
        }

        val payload = JSONObject()
            .put("name", "ticket-$safeName")
            .put("type", 0)
            .put("permission_overwrites", overwrites)

        val respStr = postJson("https://discord.com/api/v10/guilds/$guildId/channels", payload)
        if (respStr == null) {
            editOriginalReply(interactionToken, "⚠️ 建立工單失敗，請確認機器人擁有「管理頻道」權限！")
            return
        }

        val newChannelId = JSONObject(respStr).getString("id")
        editOriginalReply(interactionToken, "✅ 已為你建立工單：<#$newChannelId>")
        appendLog("🎫 已為 $username 建立工單頻道 ticket-$safeName")

        // 在新開的工單內發送歡迎卡片與關閉按鈕
        val roleMention = if (supportRoleId.isNotEmpty()) " <@&$supportRoleId>" else ""
        val embed = JSONObject()
            .put("title", "🎫 歡迎來到專屬工單")
            .put("description", "你好 <@$userId>，請直接在此說明你的問題，管理員將會盡快回覆你。\n問題解決後請點擊下方按鈕關閉工單。")
            .put("color", 0x5865F2)

        val closeBtn = JSONObject()
            .put("type", 2)
            .put("style", 4) // 紅色危險按鈕
            .put("label", "🔒 關閉工單")
            .put("custom_id", "ticket_close")

        val msgPayload = JSONObject()
            .put("content", "<@$userId>$roleMention")
            .put("embeds", JSONArray().put(embed))
            .put("components", JSONArray().put(JSONObject().put("type", 1).put("components", JSONArray().put(closeBtn))))

        postJson("https://discord.com/api/v10/channels/$newChannelId/messages", msgPayload)
    }

    // =====================================================
    // 功能 4：領取身分組系統
    // =====================================================
    fun sendRolePanel(channelId: String, title: String, roles: List<Pair<String, String>>) {
        serviceScope.launch {
            val embed = JSONObject()
                .put("title", title)
                .put("description", "點擊下方按鈕即可領取身分組；若已擁有，再次點擊可移除。")
                .put("color", 0x57F287)

            val buttons = JSONArray()
            roles.take(5).forEach { (roleId, label) ->
                buttons.put(
                    JSONObject()
                        .put("type", 2)
                        .put("style", 1)
                        .put("label", label)
                        .put("custom_id", "role_toggle:$roleId")
                )
            }

            val payload = JSONObject()
                .put("embeds", JSON
