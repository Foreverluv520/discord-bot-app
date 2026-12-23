package com.example.discordbot

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val mainRoot = findViewById<View>(R.id.mainRoot)
        val basePad = (14 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(mainRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(basePad + bars.left, basePad + bars.top, basePad + bars.right, basePad + bars.bottom)
            insets
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }

        val tvStatusHeader = findViewById<TextView>(R.id.tvStatusHeader)
        val btnTabConnect = findViewById<Button>(R.id.btnTabConnect)
        val btnTabFeatures = findViewById<Button>(R.id.btnTabFeatures)
        val btnTabLogs = findViewById<Button>(R.id.btnTabLogs)
        val layoutConnect = findViewById<View>(R.id.layoutConnect)
        val layoutFeatures = findViewById<View>(R.id.layoutFeatures)
        val layoutLogs = findViewById<View>(R.id.layoutLogs)

        fun switchTab(tab: Int) {
            layoutConnect.visibility = if (tab == 0) View.VISIBLE else View.GONE
            layoutFeatures.visibility = if (tab == 1) View.VISIBLE else View.GONE
            layoutLogs.visibility = if (tab == 2) View.VISIBLE else View.GONE
        }
        btnTabConnect.setOnClickListener { switchTab(0) }
        btnTabFeatures.setOnClickListener { switchTab(1) }
        btnTabLogs.setOnClickListener { switchTab(2) }

        val etToken = findViewById<EditText>(R.id.etToken)
        val rgProxyType = findViewById<RadioGroup>(R.id.rgProxyType)
        val etProxyHost = findViewById<EditText>(R.id.etProxyHost)
        val etProxyPort = findViewById<EditText>(R.id.etProxyPort)
        val btnToggle = findViewById<Button>(R.id.btnToggle)

        val etChannelId = findViewById<EditText>(R.id.etChannelId)
        val etMessageContent = findViewById<EditText>(R.id.etMessageContent)
        val btnSendMessage = findViewById<Button>(R.id.btnSendMessage)

        val etGiveawayPrize = findViewById<EditText>(R.id.etGiveawayPrize)
        val etGiveawayDesc = findViewById<EditText>(R.id.etGiveawayDesc)
        val etGiveawayMinutes = findViewById<EditText>(R.id.etGiveawayMinutes)
        val etGiveawayWinners = findViewById<EditText>(R.id.etGiveawayWinners)
        val btnStartGiveaway = findViewById<Button>(R.id.btnStartGiveaway)

        val etTicketTitle = findViewById<EditText>(R.id.etTicketTitle)
        val etSupportRoleId = findViewById<EditText>(R.id.etSupportRoleId)
        val btnSendTicketPanel = findViewById<Button>(R.id.btnSendTicketPanel)

        val etRoleTitle = findViewById<EditText>(R.id.etRoleTitle)
        val etRoleEntries = findViewById<EditText>(R.id.etRoleEntries)
        val btnSendRolePanel = findViewById<Button>(R.id.btnSendRolePanel)

        val btnClearLogs = findViewById<Button>(R.id.btnClearLogs)
        val tvLogs = findViewById<TextView>(R.id.tvLogs)
        val scrollLogs = findViewById<ScrollView>(R.id.scrollViewLogs)

        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
        etToken.setText(prefs.getString("token", ""))
        etProxyHost.setText(prefs.getString("proxy_host", "127.0.0.1"))
        etProxyPort.setText(prefs.getString("proxy_port", "7890"))
        etChannelId.setText(prefs.getString("channel_id", ""))
        etSupportRoleId.setText(prefs.getString("support_role_id", ""))
        etRoleEntries.setText(prefs.getString("role_entries", ""))
        when (prefs.getString("proxy_type", "NONE")) {
            "HTTP" -> rgProxyType.check(R.id.rbHttp)
            "SOCKS" -> rgProxyType.check(R.id.rbSocks)
            else -> rgProxyType.check(R.id.rbNone)
        }

        lifecycleScope.launch {
            BotService.isRunning.collect { running ->
                btnToggle.text = if (running) "停止機器人" else "啟動機器人"
                if (!running) tvStatusHeader.text = "● 未連線 | Discord Bot 控制台"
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
            if (token.isEmpty()) {
                toast("請先輸入 Bot Token！")
                return@setOnClickListener
            }
            val proxyType = when (rgProxyType.checkedRadioButtonId) {
                R.id.rbHttp -> "HTTP"
                R.id.rbSocks -> "SOCKS"
                else -> "NONE"
            }
            val proxyHost = etProxyHost.text.toString().trim()
            val proxyPort = etProxyPort.text.toString().trim().toIntOrNull() ?: 0

            prefs.edit()
                .putString("token", token)
                .putString("proxy_type", proxyType)
                .putString("proxy_host", proxyHost)
                .putString("proxy_port", proxyPort.toString())
                .apply()

            val intent = Intent(this, BotService::class.java).apply {
                putExtra("TOKEN", token)
                putExtra("PROXY_TYPE", proxyType)
                putExtra("PROXY_HOST", proxyHost)
                putExtra("PROXY_PORT", proxyPort)
            }
            ContextCompat.startForegroundService(this, intent)
        }

        fun getReadyServiceAndChannel(): Pair<BotService, String>? {
            val svc = BotService.instance
            if (!BotService.isRunning.value || svc == null) {
                toast("請先啟動機器人並確認已上線！")
                return null
            }
            val channelId = etChannelId.text.toString().trim()
            if (channelId.isEmpty()) {
                toast("請先輸入目標頻道 ID！")
                return null
            }
            prefs.edit().putString("channel_id", channelId).apply()
            return svc to channelId
        }

        btnSendMessage.setOnClickListener {
            val (svc, channelId) = getReadyServiceAndChannel() ?: return@setOnClickListener
            val text = etMessageContent.text.toString().trim()
            if (text.isEmpty()) {
                toast("請輸入訊息內容")
                return@setOnClickListener
            }
            svc.sendDiscordMessage(channelId, text)
            etMessageContent.setText("")
            toast("已發送訊息！")
        }

        btnStartGiveaway.setOnClickListener {
            val (svc, channelId) = getReadyServiceAndChannel() ?: return@setOnClickListener
            val prize = etGiveawayPrize.text.toString().trim()
            val desc = etGiveawayDesc.text.toString().trim()
            val minutes = etGiveawayMinutes.text.toString().trim().toLongOrNull() ?: 1L
            val winners = etGiveawayWinners.text.toString().trim().toIntOrNull() ?: 1
            if (prize.isEmpty() || minutes <= 0 || winners <= 0) {
                toast("請填寫正確的獎品名稱、分鐘數與獲獎人數")
                return@setOnClickListener
            }
            svc.createGiveaway(channelId, prize, desc, minutes * 60_000L, winners)
            toast("已發起抽獎！")
        }

        btnSendTicketPanel.setOnClickListener {
            val (svc, channelId) = getReadyServiceAndChannel() ?: return@setOnClickListener
            val title = etTicketTitle.text.toString().trim().ifEmpty { "📩 客服支援與聯繫中心" }
            val supportRole = etSupportRoleId.text.toString().trim()
            prefs.edit().putString("support_role_id", supportRole).apply()
            svc.sendTicketPanel(channelId, title, supportRole)
            toast("已發送開單面板！")
        }

        btnSendRolePanel.setOnClickListener {
            val (svc, channelId) = getReadyServiceAndChannel() ?: return@setOnClickListener
            val title = etRoleTitle.text.toString().trim().ifEmpty { "🏷️ 自助領取身分組" }
            val raw = etRoleEntries.text.toString().trim()
            if (raw.isEmpty()) {
                toast("請輸入至少一組身分組名稱或 ID")
                return@setOnClickListener
            }
            prefs.edit().putString("role_entries", raw).apply()
            val pairs = raw.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { line ->
                    val parts = line.split(":", "：", limit = 2)
                    if (parts.size == 2 && parts[0].trim().isNotEmpty() && parts[1].trim().isNotEmpty()) {
                        parts[0].trim() to parts[1].trim()
                    } else if (parts.size == 1) {
                        line to line
                    } else null
                }
                .take(5)

            if (pairs.isEmpty()) {
                toast("格式不正確，請輸入身分組名稱或「名稱:按鈕文字」")
                return@setOnClickListener
            }
            svc.sendRolePanel(channelId, title, pairs)
            toast("正在發送領身分面板...")
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
