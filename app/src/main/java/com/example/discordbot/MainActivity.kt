package com.example.discordbot

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Android 13+ 請求通知權限（前景服務通知需要）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }

        val etToken = findViewById<EditText>(R.id.etToken)
        val rgProxyType = findViewById<RadioGroup>(R.id.rgProxyType)
        val etProxyHost = findViewById<EditText>(R.id.etProxyHost)
        val etProxyPort = findViewById<EditText>(R.id.etProxyPort)
        val btnToggle = findViewById<Button>(R.id.btnToggle)
        val tvLogs = findViewById<TextView>(R.id.tvLogs)
        val scrollLogs = findViewById<ScrollView>(R.id.scrollViewLogs)

        // 讀取上次儲存的設定
        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
        etToken.setText(prefs.getString("token", ""))
        etProxyHost.setText(prefs.getString("proxy_host", "127.0.0.1"))
        etProxyPort.setText(prefs.getString("proxy_port", "7890"))
        when (prefs.getString("proxy_type", "NONE")) {
            "HTTP" -> rgProxyType.check(R.id.rbHttp)
            "SOCKS" -> rgProxyType.check(R.id.rbSocks)
            else -> rgProxyType.check(R.id.rbNone)
        }

        // 即時更新按鈕與日誌畫面
        lifecycleScope.launch {
            BotService.isRunning.collect { running ->
                btnToggle.text = if (running) "停止機器人" else "啟動機器人"
            }
        }
        lifecycleScope.launch {
            BotService.logText.collect { log ->
                tvLogs.text = log
                scrollLogs.post { scrollLogs.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }

        btnToggle.setOnClickListener {
            if (BotService.isRunning.value) {
                stopService(Intent(this, BotService::class.java))
                return@setOnClickListener
            }

            val token = etToken.text.toString().trim()
            if (token.isEmpty()) {
                Toast.makeText(this, "請先輸入 Bot Token！", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val proxyType = when (rgProxyType.checkedRadioButtonId) {
                R.id.rbHttp -> "HTTP"
                R.id.rbSocks -> "SOCKS"
                else -> "NONE"
            }
            val proxyHost = etProxyHost.text.toString().trim()
            val proxyPort = etProxyPort.text.toString().trim().toIntOrNull() ?: 0

            // 儲存設定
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
    }
}
