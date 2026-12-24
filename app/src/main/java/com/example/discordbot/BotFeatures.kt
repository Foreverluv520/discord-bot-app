package com.example.discordbot

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap

data class Poll(
    val id: String,
    val channelId: String,
    var messageId: String?,
    val question: String,
    val options: List<String>,
    val votes: ConcurrentHashMap<String, Int> = ConcurrentHashMap()
)

class BotFeatures(
    context: Context,
    private val scope: CoroutineScope,
    private val api: DiscordApi,
    private val log: (String) -> Unit
) {
    private val replyPrefs = context.getSharedPreferences("autoreply_store", Context.MODE_PRIVATE)
    private val polls = ConcurrentHashMap<String, Poll>()

    fun handleInteraction(customId: String, id: String, token: String, userId: String, username: String): Boolean {
        if (!customId.startsWith("poll_vote:")) return false
        val parts = customId.removePrefix("poll_vote:").split(":", limit = 2)
        if (parts.size != 2) return true
        val poll = polls[parts[0]]
        val optIdx = parts[1].toIntOrNull() ?: return true
        if (poll == null || optIdx !in poll.options.indices) {
            api.replyInteraction(id, token, "❌ 這場投票已過期（重啟後舊投票不保留）。", true)
            return true
        }
        val prev = poll.votes[userId]
        val replyMsg = if (prev == optIdx) {
            poll.votes.remove(userId)
            "🗑️ 已取消你的投票！"
        } else {
            poll.votes[userId] = optIdx
            "✅ 已投票給：**${poll.options[optIdx]}**"
        }
        api.replyInteraction(id, token, replyMsg, true)
        poll.messageId?.let { mid ->
            api.patchJson("https://discord.com/api/v10/channels/${poll.channelId}/messages/$mid", buildPollPayload(poll))
        }
        log("📊 $username 參與了投票「${poll.question}」")
        return true
    }

    fun createPoll(channelId: String, question: String, options: List<String>) {
        scope.launch {
            val pid = UUID.randomUUID().toString().take(8)
            val poll = Poll(pid, channelId, null, question, options.take(5))
            polls[pid] = poll
            val resp = api.postJson("https://discord.com/api/v10/channels/$channelId/messages", buildPollPayload(poll))
            if (!resp.isNullOrEmpty()) {
                poll.messageId = JSONObject(resp).optString("id")
                log("📊 已發起投票「$question」")
            }
        }
    }

    private fun buildPollPayload(poll: Poll): JSONObject {
        val total = poll.votes.size
        val desc = buildString {
            poll.options.forEachIndexed { i, opt ->
                val cnt = poll.votes.values.count { it == i }
                val pct = if (total == 0) 0 else (cnt * 100 / total)
                val filled = if (total == 0) 0 else (cnt * 10 / total)
                val bar = "█".repeat(filled) + "░".repeat(10 - filled)
                append("**${i + 1}. $opt**\n`$bar` **$pct%** ($cnt 票)\n\n")
            }
            append("👥 總投票數：**$total** 票（再次點擊相同選項可取消）")
        }
        val embed = JSONObject().put("title", "📊 $questionOrTitle(poll.question)").put("description", desc).put("color", 0x5865F2)
        val row = JSONArray()
        poll.options.forEachIndexed { i, opt ->
            row.put(JSONObject().put("type", 2).put("style", 1).put("label", "${i + 1}. ${opt.take(20)}").put("custom_id", "poll_vote:${poll.id}:$i"))
        }
        return JSONObject().put("embeds", JSONArray().put(embed)).put("components", JSONArray().put(JSONObject().put("type", 1).put("components", row)))
    }

    private fun questionOrTitle(q: String): String = q

    fun handleMessage(data: JSONObject, giveawayManager: GiveawayManager?): Boolean {
        val author = data.optJSONObject("author") ?: return false
        val userId = author.optString("id", "")
        val username = author.optString("username", "用戶")
        val content = data.optString("content", "").trim()
        val channelId = data.optString("channel_id", "")
        val guildId = data.optString("guild_id", "")
        val msgId = data.optString("id", "")
        val member = data.optJSONObject("member")

        when {
            content.equals("!help", true) || content == "!指令" -> {
                sendHelpEmbed(channelId)
                return true
            }
            content.equals("!ping", true) -> {
                api.sendMessage(channelId, "Pong! 千羽正在手機上運行中 📱")
                return true
            }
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
                    else api.sendMessage(channelId, "格式範例：`!抽獎 5m Discord Nitro`")
                }
                return true
            }
            content.startsWith("!投票 ") -> {
                val parts = content.removePrefix("!投票 ").split("|", "｜").map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.size >= 3) createPoll(channelId, parts[0], parts.drop(1).take(5))
                else api.sendMessage(channelId, "格式範例：`!投票 今晚吃什麼 | 火鍋 | 燒肉 | 鹹酥雞`")
                return true
            }
            content.startsWith("!清除 ") || content.startsWith("!clear ") -> {
                val count = content.substringAfter(" ").trim().toIntOrNull()
                if (count == null || count !in 1..99) {
                    api.sendMessage(channelId, "請輸入 1～99 的數量，例如：`!清除 10`")
                } else if (guildId.isNotEmpty()) {
                    scope.launch { bulkDelete(guildId, channelId, msgId, userId, member, count) }
                }
                return true
            }
            content.startsWith("!說 ") -> {
                val sayText = content.removePrefix("!說 ").trim()
                if (sayText.isNotEmpty() && guildId.isNotEmpty()) {
                    scope.launch {
                        if (hasManagePerm(guildId, userId, member)) {
                            api.deleteJson("https://discord.com/api/v10/channels/$channelId/messages/$msgId")
                            api.sendMessage(channelId, sayText)
                        } else {
                            api.sendMessage(channelId, "❌ 只有管理員可以使用 `!說` 指令！")
                        }
                    }
                }
                return true
            }
            content == "!運勢" -> {
                val today = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
                val fortunes = listOf(
                    "🌟 **大吉** — 今天手氣超旺，快去參加抽獎！",
                    "✨ **中吉** — 諸事順利，適合找朋友一起開黑！",
                    "🍀 **小吉** — 平平安安就是福，記得多喝水喔～",
                    "🌤️ **末吉** — 保持耐心，好運就在轉角處！",
                    "🌧️ **小凶** — 今天低調一點，早點休息明天會更好！"
                )
                val idx = Math.abs((userId + today).hashCode()) % fortunes.size
                api.sendMessage(channelId, "🔮 <@$userId> 今日運勢：${fortunes[idx]}")
                return true
            }
            content.startsWith("!選擇 ") -> {
                val opts = content.removePrefix("!選擇 ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (opts.size >= 2) api.sendMessage(channelId, "🤔 我幫你選擇：**${opts.random()}**！")
                else api.sendMessage(channelId, "請用空格隔開至少 2 個選項，例如：`!選擇 睡覺 打電動`")
                return true
            }
            content == "!擲骰" || content.startsWith("!擲骰 ") -> {
                val max = content.removePrefix("!擲骰").trim().toIntOrNull()?.coerceIn(2, 10000) ?: 6
                api.sendMessage(channelId, "🎲 $username 擲出了 **${(1..max).random()}** 點（1～$max）！")
                return true
            }
            content == "!頭像" || content.startsWith("!頭像 ") -> {
                val mentions = data.optJSONArray("mentions")
                val target = if (mentions != null && mentions.length() > 0) mentions.getJSONObject(0) else author
                val tid = target.getString("id")
                val tname = target.optString("username", "用戶")
                val av = target.optString("avatar", "")
                val url = if (av.isNotEmpty()) "https://cdn.discordapp.com/avatars/$tid/$av.png?size=512"
                else "https://cdn.discordapp.com/embed/avatars/0.png"
                val embed = JSONObject().put("title", "🖼️ $tname 的頭像").put("color", 0x5865F2).put("image", JSONObject().put("url", url))
                scope.launch { api.postJson("https://discord.com/api/v10/channels/$channelId/messages", JSONObject().put("embeds", JSONArray().put(embed))) }
                return true
            }
        }

        // 自訂關鍵字自動回覆比對
        val rulesRaw = replyPrefs.getString("rules", "") ?: ""
        for (line in rulesRaw.lines()) {
            val parts = line.split(":", "：", limit = 2)
            if (parts.size != 2) continue
            val key = parts[0].trim()
            val reply = parts[1].trim()
            if (key.isEmpty() || reply.isEmpty()) continue
            val matched = if (key.startsWith("*")) {
                content.contains(key.drop(1), ignoreCase = true)
            } else {
                content.equals(key, ignoreCase = true)
            }
            if (matched) {
                api.sendMessage(channelId, reply)
                return true
            }
        }
        return false
    }

    private fun sendHelpEmbed(channelId: String) {
        scope.launch {
            val desc = buildString {
                append("**📌 常用與活動指令**\n")
                append("▸ `!ping` — 檢查機器人狀態\n")
                append("▸ `!抽獎 <時間> <獎品>` — 發起抽獎 (例：`!抽獎 10m Nitro`)\n")
                append("▸ `!投票 <題目> | <選項1> | <選項2>` — 發起按鈕投票\n\n")
                append("**🎲 趣味與工具指令**\n")
                append("▸ `!運勢` — 每日運勢占卜\n")
                append("▸ `!選擇 <A> <B> ...` — 隨機幫你做決定\n")
                append("▸ `!擲骰 [最大值]` — 擲骰子 (預設 6 點)\n")
                append("▸ `!頭像 [@某人]` — 查看高清大頭貼\n\n")
                append("**🛡️ 管理員指令**\n")
                append("▸ `!清除 <1~99>` — 批量刪除頻道訊息\n")
                append("▸ `!說 <內容>` — 機器人幫你發言\n\n")
                append("💡 開單面板、領身分組與自訂關鍵字可在「千羽」App 面板設定！")
            }
            val embed = JSONObject().put("title", "📖 千羽機器人指令手冊").put("description", desc).put("color", 0x5865F2)
            if (api.botAvatarUrl.isNotEmpty()) embed.put("thumbnail", JSONObject().put("url", api.botAvatarUrl))
            api.postJson("https://discord.com/api/v10/channels/$channelId/messages", JSONObject().put("embeds", JSONArray().put(embed)))
        }
    }

    private fun hasManagePerm(guildId: String, userId: String, member: JSONObject?): Boolean {
        val guildResp = api.getJson("https://discord.com/api/v10/guilds/$guildId") ?: return false
        if (JSONObject(guildResp).optString("owner_id") == userId) return true
        val rolesResp = api.getJson("https://discord.com/api/v10/guilds/$guildId/roles") ?: return false
        val roleArr = JSONArray(rolesResp)
        val rolePerms = HashMap<String, Long>()
        for (i in 0 until roleArr.length()) {
            val r = roleArr.getJSONObject(i)
            rolePerms[r.getString("id")] = r.optString("permissions").toLongOrNull() ?: 0L
        }
        var totalPerm = rolePerms[guildId] ?: 0L
        member?.optJSONArray("roles")?.let { mr ->
            for (i in 0 until mr.length()) totalPerm = totalPerm or (rolePerms[mr.getString(i)] ?: 0L)
        }
        return (totalPerm and (0x8L or 0x2000L)) != 0L
    }

    private suspend fun bulkDelete(guildId: String, channelId: String, cmdMsgId: String, userId: String, member: JSONObject?, count: Int) {
        if (!hasManagePerm(guildId, userId, member)) {
            api.sendMessage(channelId, "❌ 你沒有「管理訊息」權限！")
            return
        }
        val fetchLimit = (count + 1).coerceAtMost(100)
        val msgsStr = api.getJson("https://discord.com/api/v10/channels/$channelId/messages?limit=$fetchLimit") ?: return
        val arr = JSONArray(msgsStr)
        val ids = mutableListOf<String>()
        for (i in 0 until arr.length()) ids.add(arr.getJSONObject(i).getString("id"))

        if (ids.size <= 1) {
            api.deleteJson("https://discord.com/api/v10/channels/$channelId/messages/$cmdMsgId")
            return
        }
        val res = api.postJson("https://discord.com/api/v10/channels/$channelId/messages/bulk-delete", JSONObject().put("messages", JSONArray(ids)))
        if (res != null) {
            val note = api.postJson("https://discord.com/api/v10/channels/$channelId/messages", JSONObject().put("content", "🧹 已清除 ${ids.size - 1} 則訊息！"))
            log("🧹 清理了頻道 $channelId 的 ${ids.size - 1} 則訊息")
            if (!note.isNullOrEmpty()) {
                val noteId = JSONObject(note).optString("id")
                delay(3000)
                if (noteId.isNotEmpty()) api.deleteJson("https://discord.com/api/v10/channels/$channelId/messages/$noteId")
            }
        }
    }
}
