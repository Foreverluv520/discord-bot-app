package com.example.discordbot

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class MainActivity : AppCompatActivity() {

    private val pickAvatarLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val svc = BotService.instance
        if (!BotService.isRunning.value || svc == null) {
            toast("請先啟動機器人再更換頭像！")
            return@registerForActivityResult
        }
        toast("正在處理並上傳頭像...")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                if (bmp == null) {
                    withContext(Dispatchers.Main) { toast("無法讀取這張圖片") }
                    return@launch
                }
                val maxDim = 256
                val scale = minOf(maxDim.toFloat() / bmp.width, maxDim.toFloat() / bmp.height, 1f)
                val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.PNG, 100, baos)
                val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                svc.updateBotAvatar("data:image/png;base64,$b64")
                withContext(Dispatchers.Main) { toast("已送出頭像更新，請看日誌確認！") }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { toast("處理圖片失敗：${e.message}") }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
        val mainRoot = findViewById<View>(R.id.mainRoot)
        val basePad = (14 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(mainRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(basePad + bars.left, basePad + bars.top, basePad + bars.right, basePad + bars.bottom)
            insets
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }

        val tvStatusHeader = findViewById<TextView>(R.id.tvStatusHeader)
        val btnTabConnect = findViewById<Button>(R.id.btnTabConnect)
        val btnTabFeatures = findViewById<Button>(R.id.btnTabFeatures)
        val btnTabHelp = findViewById<Button>(R.id.btnTabHelp)
        val btnTabLogs = findViewById<Button>(R.id.btnTabLogs)
        val layoutConnect = findViewById<View>(R.id.layoutConnect)
        val layoutFeatures = findViewById<View>(R.id.layoutFeatures)
        val layoutHelp = findViewById<View>(R.id.layoutHelp)
        val layoutLogs = findViewById<View>(R.id.layoutLogs)

        fun switchTab(tab: Int) {
            layoutConnect.visibility = if (tab == 0) View.VISIBLE else View.GONE
            layoutFeatures.visibility = if (tab == 1) View.VISIBLE else View.GONE
            layoutHelp.visibility = if (tab == 2) View.VISIBLE else View.GONE
            layoutLogs.visibility = if (tab == 3) View.VISIBLE else View.GONE
            val active = ColorStateList.valueOf(Color.parseColor("#5865F2"))
            val inactive = ColorStateList.valueOf(Color.parseColor("#2B2D31"))
            btnTabConnect.backgroundTintList = if (tab == 0) active else inactive
            btnTabFeatures.backgroundTintList = if (tab == 1) active else inactive
            btnTabHelp.backgroundTintList = if (tab == 2) active else inactive
            btnTabLogs.backgroundTintList = if (tab == 3) active else inactive
        }
        switchTab(0)
        btnTabConnect.setOnClickListener { switchTab(0) }
        btnTabFeatures.setOnClickListener { switchTab(1) }
        btnTabHelp.setOnClickListener { switchTab(2) }
        btnTabLogs.setOnClickListener { switchTab(3) }

        val etToken = findViewById<EditText>(R.id.etToken)
        val rgProxyType = findViewById<RadioGroup>(R.id.rgProxyType)
        val etProxyHost = findViewById<EditText>(R.id.etProxyHost)
        val etProxyPort = findViewById<EditText>(R.id.etProxyPort)
        val btnToggle = findViewById<Button>(R.id.btnToggle)

        val rgStatus = findViewById<RadioGroup>(R.id.rgStatus)
        val rgActivityType = findViewById<RadioGroup>(R.id.rgActivityType)
        val etActivityText = findViewById<EditText>(R.id.etActivityText)
        val btnApplyPresence = findViewById<Button>(R.id.btnApplyPresence)
        val etNewBotName = findViewById<EditText>(R.id.etNewBotName)
        val btnChangeBotName = findViewById<Button>(R.id.btnChangeBotName)
        val btnChangeBotAvatar = findViewById<Button>(R.id.btnChangeBotAvatar)

        val etChannelId = findViewById<EditText>(R.id.etChannelId)
        val etMessageContent = findViewById<EditText>(R.id.etMessageContent)
        val btnSendMessage = findViewById<Button>(R.id.btnSendMessage)

        val etGiveawayPrize = findViewById<EditText>(R.id.etGiveawayPrize)
        val etGiveawayDesc = findViewById<EditText>(R.id.etGiveawayDesc)
        val etGiveawayMinutes = findViewById<EditText>(R.id.etGiveawayMinutes)
        val etGiveawayWinners = findViewById<EditText>(R.id.etGiveawayWinners)
        val btnStartGiveaway = findViewById<Button>(R.id.btnStartGiveaway)

        val etPollQuestion = findViewById<EditText>(R.id.etPollQuestion)
        val etPollOptions = findViewById<EditText>(R.id.etPollOptions)
        val btnStartPoll = findViewById<Button>(R.id.btnStartPoll)

        val etTicketTitle = findViewById<EditText>(R.id.etTicketTitle)
        val etSupportRoleId = findViewById<EditText>(R.id.etSupportRoleId)
        val btnSendTicketPanel = findViewById<Button>(R.id.btnSendTicketPanel)

        val etRoleTitle = findViewById<EditText>(R.id.etRoleTitle)
        val etRoleEntries = findViewById<EditText>(R.id.etRoleEntries)
        val btnSendRolePanel = findViewById<Button>(R.id.btnSendRolePanel)

        val etAutoReplies = findViewById<EditText>(R.id.etAutoReplies)
        val btnSaveAutoReplies = findViewById<Button>(R.id.btnSaveAutoReplies)

        val btnClearLogs = findViewById<Button>(R.id.btnClearLogs)
        val tvLogs = findViewById<TextView>(R.id.tvLogs)
        val scrollLogs = findViewById<ScrollView>(R.id.scrollViewLogs)

        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
        val replyPrefs = getSharedPreferences("autoreply_store", MODE_PRIVATE)
        etToken.setText(prefs.getString("token", ""))
        etProxyHost.setText(prefs.getString("proxy_host", "127.0.0.1"))
        etProxyPort.setText(prefs.getString("proxy_port", "7890"))
        etActivityText.setText(prefs.getString("activity_text", ""))
        etChannelId.setText(prefs.getString("channel_id", ""))
        etSupportRoleId.setText(prefs.getString("support_role_id", ""))
        etRoleEntries.setText(prefs.getString("role_entries", ""))
        etAutoReplies.setText(replyPrefs.getString("rules", ""))

        when (prefs.getString("proxy_type", "NONE")) {
            "HTTP" -> rgProxyType.check(R.id.rbHttp)
            "SOCKS" -> rgProxyType.check(R.id.rbSocks)
            else -> rgProxyType.check(R.id.rbNone)
        }
        when (prefs.getString("presence_status", "online")) {
            "idle" -> rgStatus.check(R.id.rbIdle)
            "dnd" -> rgStatus.check(R.id.rbDnd)
            "invisible" -> rgStatus.check(R.id.rbInvisible)
            else -> rgStatus.check(R.id.rbOnline)
        }
        when (prefs.getInt("activity_type", -1)) {
            0 -> rgActivityType.check(R.id.rbActPlay)
            2 -> rgActivityType.check(R.id.rbActListen)
            3 -> rgActivityType.check(R.id.rbActWatch)
            else -> rgActivityType.check(R.id.rbActNone)
        }

        lifecycleScope.launch {
            BotService.isRunning.collect { running ->
                btnToggle.text = if (running) "停止機器人" else "啟動機器人"
                btnToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (running) "#DA373C" else "#5865F2"))
                if (!running) tvStatusHeader.text = "● 未連線 | 千羽控制中心"
            }
        }
        lifecycleScope.launch {
            BotService.botName.collect { name ->
                if (BotService.isRunning.value && name.isNotEmpty()) {
                    tvStatusHeader.text = "🟢 已上線：$name"
                }
            }
        }
        lifecycleScope.launch {
            BotService.logText.collect { log ->
                tvLogs.text = log
                scrollLogs.post { scrollLogs.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }

        btnClearLogs.setOnClickListener { BotService.clearLogs() }

        btnToggle.setOnClickListener {
            if (BotService.isRunning.value) {
                stopService(Intent(this, BotService::class.java))
                return@setOnClickListener
            }
            val token = etToken.text.toString().trim()
            if (token.isEmpty()) { toast("請先輸入 Bot Token！"); return@setOnClickListener }
            val proxyType = when (rgProxyType.checkedRadioButtonId) {
                R.id.rbHttp -> "HTTP"
                R.id.rbSocks -> "SOCKS"
                else -> "NONE"
            }
            val proxyHost = etProxyHost.text.toString().trim()
            val proxyPort = etProxyPort.text.toString().trim().toIntOrNull() ?: 0
            prefs.edit().putString("token", token).putString("proxy_type", proxyType).putString("proxy_host", proxyHost).putString("proxy_port", proxyPort.toString()).apply()

            val intent = Intent(this, BotService::class.java).apply {
                putExtra("TOKEN", token); putExtra("PROXY_TYPE", proxyType); putExtra("PROXY_HOST", proxyHost); putExtra("PROXY_PORT", proxyPort)
            }
            ContextCompat.startForegroundService(this, intent)
        }

        btnApplyPresence.setOnClickListener {
            val status = when (rgStatus.checkedRadioButtonId) {
                R.id.rbIdle -> "idle"; R.id.rbDnd -> "dnd"; R.id.rbInvisible -> "invisible"; else -> "online"
            }
            val actType = when (rgActivityType.checkedRadioButtonId) {
                R.id.rbActPlay -> 0; R.id.rbActListen -> 2; R.id.rbActWatch -> 3; else -> -1
            }
            val actText = etActivityText.text.toString().trim()
            prefs.edit().putString("presence_status", status).putInt("activity_type", actType).putString("activity_text", actText).apply()
            val svc = BotService.instance
            if (BotService.isRunning.value && svc != null) {
                svc.updatePresence(status, actType, actText); toast("已更新上線狀態！")
            } else toast("已儲存，下次啟動時自動套用！")
        }

        btnChangeBotName.setOnClickListener {
            val svc = BotService.instance
            if (!BotService.isRunning.value || svc == null) { toast("請先啟動機器人！"); return@setOnClickListener }
            val newName = etNewBotName.text.toString().trim()
            if (newName.length < 2) { toast("名稱至少需要 2 個字"); return@setOnClickListener }
            svc.updateBotName(newName); toast("已送出改名請求，請看日誌！")
        }

        btnChangeBotAvatar.setOnClickListener { pickAvatarLauncher.launch("image/*") }

        fun getReadyServiceAndChannel(): Pair<BotService, String>? {
            val svc = BotService.instance
            if (!BotService.isRunning.value || svc == null) { toast("請先啟動機器人！"); return null }
            val channelId = etChannelId.text.toString().trim()
            if (channelId.isEmpty()) { toast("請先輸入目標頻道 ID！"); return null }
            prefs.edit().putString("channel_id", channelId).apply()
            return svc to channelId
        }

        btnSendMessage.setOnClickListener {
            val (svc, channelId) = getReadyServiceAndChannel() ?: return@setOnClickListener
            val text = etMessageContent.text.toString().trim()
            if (text.isEmpty()) { toast("請輸入訊息內容"); return@setOnClickListener }
            svc.sendDiscordMessage(channelId, text); etMessageContent.setText(""); toast("已發送訊息！")
        }

        btnStartGiveaway.setOnClickListener {
            val (svc, channelId) = getReadyServiceAndChannel() ?: return@setOnClickListener
            val prize = etGiveawayPrize.text.toString().trim()
            val desc = etGiveawayDesc.text.toString().trim()
            val minutes = etGiveawayMinutes.text.toString().trim().toLongOrNull() ?: 1L
            val winners = etGiveawayWinners.text.toString().trim().toIntOrNull() ?: 1
            if (prize.isEmpty() || minutes <= 0 || winners <= 0) { toast("請填寫正確的獎品、分鐘數與人數"); return@setOnClickListener }
            svc.createGiveaway(channelId, prize, desc, minutes * 60_000L, winners); toast("已發起抽獎！")
        }

        btnStartPoll.setOnClickListener {
            val (svc, channelId) = getReadyServiceAndChannel() ?: return@setOnClickListener
            val q = etPollQuestion.text.toString().trim()
            val opts = etPollOptions.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }.take(5)
            if (q.isEmpty() || opts.size < 2) { toast("請填寫投票題目與至少 2 個選項"); return@setOnClickListener }
            svc.createPoll(channelId, q, opts); toast("已發起投票！")
        }

        btnSendTicketPanel.setOnClickListener {
            val (svc, channelId) = getReadyServiceAndChannel() ?: return@setOnClickListener
            val title = etTicketTitle.text.toString().trim().ifEmpty { "📩 客服支援與聯繫中心" }
            val supportRole = etSupportRoleId.text.toString().trim()
            prefs.edit().putString("support_role_id", supportRole).apply()
            svc.sendTicketPanel(channelId, title, supportRole); toast("已發送開單面板！")
        }

        btnSendRolePanel.setOnClickListener {
            val (svc, channelId) = getReadyServiceAndChannel() ?: return@setOnClickListener
            val title = etRoleTitle.text.toString().trim().ifEmpty { "🏷️ 自助領取身分組" }
            val raw = etRoleEntries.text.toString().trim()
            if (raw.isEmpty()) { toast("請輸入身分組名稱或 ID"); return@setOnClickListener }
            prefs.edit().putString("role_entries", raw).apply()
            val pairs = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { line ->
                val p = line.split(":", "：", limit = 2)
                if (p.size == 2 && p[0].trim().isNotEmpty() && p[1].trim().isNotEmpty()) p[0].trim() to p[1].trim()
                else if (p.size == 1) line to line else null
            }.take(5)
            if (pairs.isEmpty()) { toast("格式不正確"); return@setOnClickListener }
            svc.sendRolePanel(channelId, title, pairs); toast("正在發送領身分面板...")
        }

        btnSaveAutoReplies.setOnClickListener {
            replyPrefs.edit().putString("rules", etAutoReplies.text.toString()).apply()
            toast("已儲存關鍵字自動回覆規則！")
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
