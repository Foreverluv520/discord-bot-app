package com.example.discordbot

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class Giveaway(
    val id: String,
    val channelId: String,
    var messageId: String?,
    val hostId: String,
    val prize: String,
    val description: String,
    val winnerCount: Int,
    var endTimeSec: Long,
    var ended: Boolean = false,
    var winners: List<String> = emptyList(),
    val participants: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
)

class GiveawayManager(
    context: Context,
    private val scope: CoroutineScope,
    private val api: DiscordApi,
    private val log: (String) -> Unit
) {
    private val prefs = context.getSharedPreferences("giveaways_store", Context.MODE_PRIVATE)
    private val giveaways = ConcurrentHashMap<String, Giveaway>()
    private val timerJobs = ConcurrentHashMap<String, Job>()

    init {
        loadFromPrefs()
    }

    fun resumePendingTimers() {
        val nowMs = System.currentTimeMillis()
        giveaways.values.filter { !it.ended }.forEach { g ->
            val remainMs = g.endTimeSec * 1000L - nowMs
            scheduleTimer(g, if (remainMs > 0) remainMs else 1000L)
        }
    }

    fun create(channelId: String, prize: String, description: String, durationMs: Long, winnerCount: Int, hostId: String = "") {
        scope.launch {
            val gid = UUID.randomUUID().toString().take(8)
            val endSec = (System.currentTimeMillis() + durationMs) / 1000L
            val g = Giveaway(gid, channelId, null, hostId, prize, description, winnerCount, endSec)
            giveaways[gid] = g

            val respStr = api.postJson("https://discord.com/api/v10/channels/$channelId/messages", buildPayload(g))
            if (!respStr.isNullOrEmpty()) {
                g.messageId = JSONObject(respStr).optString("id")
                saveToPrefs()
                log("🎁 已發起抽獎「$prize」，將在 ${durationMs / 1000} 秒後開獎")
            }
            scheduleTimer(g, durationMs)
        }
    }

    private fun scheduleTimer(g: Giveaway, delayMs: Long) {
        timerJobs[g.id]?.cancel()
        timerJobs[g.id] = scope.launch {
            delay(delayMs)
            finishGiveaway(g.id)
        }
    }

    private fun finishGiveaway(gid: String) {
        val g = giveaways[gid] ?: return
        synchronized(g) {
            if (g.ended) return
            g.ended = true
            val joined = g.participants.toList()
            g.winners = if (joined.isEmpty()) emptyList() else joined.shuffled().take(g.winnerCount)
        }
        saveToPrefs()
        updateGiveawayMessage(g)

        val resultText = if (g.winners.isEmpty()) {
            "🎁 **【${g.prize}】** 抽獎結束！可惜本次沒有人參加 😢"
        } else {
            val mentions = g.winners.joinToString(" ") { "<@$it>" }
            "🎊 恭喜 $mentions 抽中了 **【${g.prize}】**！（共 ${g.participants.size} 人參加）"
        }
        api.postJson("https://discord.com/api/v10/channels/${g.channelId}/messages", JSONObject().put("content", resultText))
        log("🏆 抽獎「${g.prize}」已開獎！參加人數：${g.participants.size}")
    }

    fun handleInteraction(customId: String, id: String, token: String, userId: String, username: String, member: JSONObject?): Boolean {
        val gid = when {
            customId.startsWith("giveaway_join:") -> customId.removePrefix("giveaway_join:")
            customId.startsWith("giveaway_list:") -> customId.removePrefix("giveaway_list:")
            customId.startsWith("giveaway_reroll:") -> customId.removePrefix("giveaway_reroll:")
            customId.startsWith("giveaway_end:") -> customId.removePrefix("giveaway_end:")
            else -> return false
        }
        val g = giveaways[gid]
        if (g == null) {
            api.replyInteraction(id, token, "❌ 找不到這場抽獎資料（可能已被清理）。", true)
            return true
        }

        when {
            customId.startsWith("giveaway_join:") -> {
                if (g.ended) {
                    api.replyInteraction(id, token, "❌ 這場抽獎已經結束囉！", true)
                } else if (!g.participants.add(userId)) {
                    api.replyInteraction(id, token, "✅ 你已經參加過「${g.prize}」了！（目前共 ${g.participants.size} 人）", true)
                } else {
                    saveToPrefs()
                    log("🎁 $username 參加了抽獎「${g.prize}」")
                    api.replyInteraction(id, token, "🎉 成功參加「${g.prize}」！（目前共 ${g.participants.size} 人）", true)
                    updateGiveawayMessage(g)
                }
            }
            customId.startsWith("giveaway_list:") -> {
                val list = g.participants.toList()
                val msg = if (list.isEmpty()) {
                    "目前還沒有人參加這場抽獎。"
                } else {
                    val shown = list.take(50).mapIndexed { idx, uid -> "${idx + 1}. <@$uid>" }.joinToString("\n")
                    val extra = if (list.size > 50) "\n...還有 ${list.size - 50} 人" else ""
                    "📋 **目前參與者（共 ${list.size} 人）**：\n$shown$extra"
                }
                api.replyInteraction(id, token, msg, true)
            }
            customId.startsWith("giveaway_reroll:") -> {
                if (!isAdminOrHost(member, userId, g.hostId)) {
                    api.replyInteraction(id, token, "❌ 只有抽獎發起者或管理員可以重抽！", true)
                    return true
                }
                if (!g.ended) {
                    api.replyInteraction(id, token, "❌ 抽獎還沒結束，結束後才能重抽喔！", true)
                    return true
                }
                val joined = g.participants.toList()
                if (joined.isEmpty()) {
                    api.replyInteraction(id, token, "❌ 沒有人參加，無法重抽！", true)
                    return true
                }
                g.winners = joined.shuffled().take(g.winnerCount)
                saveToPrefs()
                updateGiveawayMessage(g)
                val mentions = g.winners.joinToString(" ") { "<@$it>" }
                api.replyInteraction(id, token, "✅ 已重新抽出獲獎者！", true)
                api.postJson("https://discord.com/api/v10/channels/${g.channelId}/messages", JSONObject().put("content", "🎲 **【${g.prize}】重抽結果**：恭喜 $mentions 獲得獎品！"))
                log("🎲 $username 重抽了「${g.prize}」")
            }
            customId.startsWith("giveaway_end:") -> {
                if (!isAdminOrHost(member, userId, g.hostId)) {
                    api.replyInteraction(id, token, "❌ 只有抽獎發起者或管理員可以結束抽獎！", true)
                    return true
                }
                if (g.ended) {
                    api.replyInteraction(id, token, "這場抽獎已經結束囉！", true)
                } else {
                    timerJobs.remove(gid)?.cancel()
                    g.endTimeSec = System.currentTimeMillis() / 1000L
                    api.replyInteraction(id, token, "✅ 正在立即開獎並結束抽獎...", true)
                    finishGiveaway(gid)
                }
            }
        }
        return true
    }

    private fun isAdminOrHost(member: JSONObject?, userId: String, hostId: String): Boolean {
        if (hostId.isNotEmpty() && userId == hostId) return true
        val perms = member?.optString("permissions")?.toLongOrNull() ?: 0L
        return (perms and (0x8L or 0x20L or 0x2000L)) != 0L
    }

    private fun updateGiveawayMessage(g: Giveaway) {
        val mid = g.messageId ?: return
        api.patchJson("https://discord.com/api/v10/channels/${g.channelId}/messages/$mid", buildPayload(g))
    }

    private fun buildPayload(g: Giveaway): JSONObject {
        val hostText = if (g.hostId.isNotEmpty()) "<@${g.hostId}>" else "管理員"
        val winnersText = when {
            !g.ended -> "尚未開獎"
            g.winners.isEmpty() -> "無人參加"
            else -> g.winners.joinToString(" ") { "<@$it>" }
        }
        val desc = buildString {
            if (g.description.isNotEmpty()) append("**說明**\n${g.description}\n\n")
            append("**相關資訊**\n")
            append("▸ **發起者**：$hostText\n")
            append("▸ **獎項**：${g.prize}\n")
            append("▸ **獲獎者數量**：${g.winnerCount}\n")
            append("▸ **開獎時間**：<t:${g.endTimeSec}:F> (<t:${g.endTimeSec}:R>)\n")
            append("▸ **獲獎者**：$winnersText")
        }
        val embed = JSONObject()
            .put("title", if (g.ended) "抽獎（已結束）" else "抽獎")
            .put("description", desc)
            .put("color", 0x57F287)

        if (api.botAvatarUrl.isNotEmpty()) {
            embed.put("thumbnail", JSONObject().put("url", api.botAvatarUrl))
        }
        val footer = JSONObject().put("text", api.botDisplayName.ifEmpty { "Discord Bot" })
        if (api.botAvatarUrl.isNotEmpty()) footer.put("icon_url", api.botAvatarUrl)
        embed.put("footer", footer)

        val row1 = JSONArray()
            .put(JSONObject().put("type", 2).put("style", 3).put("label", "🎉 參與抽獎 (${g.participants.size})").put("custom_id", "giveaway_join:${g.id}").put("disabled", g.ended))
            .put(JSONObject().put("type", 2).put("style", 2).put("label", "ℹ️ 查看參與者").put("custom_id", "giveaway_list:${g.id}"))
        val row2 = JSONArray()
            .put(JSONObject().put("type", 2).put("style", 2).put("label", "••• 重抽").put("custom_id", "giveaway_reroll:${g.id}").put("disabled", !g.ended))
            .put(JSONObject().put("type", 2).put("style", 4).put("label", "❌ 結束抽獎").put("custom_id", "giveaway_end:${g.id}").put("disabled", g.ended))

        val components = JSONArray()
            .put(JSONObject().put("type", 1).put("components", row1))
            .put(JSONObject().put("type", 1).put("components", row2))

        return JSONObject().put("embeds", JSONArray().put(embed)).put("components", components)
    }

    private fun saveToPrefs() {
        synchronized(prefs) {
            val arr = JSONArray()
            giveaways.values.sortedByDescending { it.endTimeSec }.take(30).forEach { g ->
                arr.put(JSONObject()
                    .put("id", g.id)
                    .put("channelId", g.channelId)
                    .put("messageId", g.messageId ?: "")
                    .put("hostId", g.hostId)
                    .put("prize", g.prize)
                    .put("description", g.description)
                    .put("winnerCount", g.winnerCount)
                    .put("endTimeSec", g.endTimeSec)
                    .put("ended", g.ended)
                    .put("winners", JSONArray(g.winners))
                    .put("participants", JSONArray(g.participants.toList()))
                )
            }
            prefs.edit().putString("list", arr.toString()).apply()
        }
    }

    private fun loadFromPrefs() {
        val raw = prefs.getString("list", null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val winners = mutableListOf<String>()
                o.optJSONArray("winners")?.let { w -> for (j in 0 until w.length()) winners.add(w.getString(j)) }
                val parts = Collections.synchronizedSet(mutableSetOf<String>())
                o.optJSONArray("participants")?.let { p -> for (j in 0 until p.length()) parts.add(p.getString(j)) }
                val g = Giveaway(
                    id = o.getString("id"),
                    channelId = o.getString("channelId"),
                    messageId = o.optString("messageId").ifEmpty { null },
                    hostId = o.optString("hostId"),
                    prize = o.getString("prize"),
                    description = o.optString("description"),
                    winnerCount = o.getInt("winnerCount"),
                    endTimeSec = o.getLong("endTimeSec"),
                    ended = o.optBoolean("ended", false),
                    winners = winners,
                    participants = parts
                )
                giveaways[g.id] = g
            }
        } catch (_: Exception) {}
    }
} g.channelId)
                    .put("messageId", g.messageId ?: "")
                    .put("hostId", g.hostId)
                    .put("prize", g.prize)
                    .put("description", g.description)
                    .put("winnerCount", g.winnerCount)
                    .put("endTimeSec", g.endTimeSec)
                    .put("ended", g.ended)
                    .put("winners", JSONArray(g.winners))
                    .put("participants", JSONArray(g.participants.toList()))
                )
            }
            prefs.edit().putString("list", arr.toString()).apply()
        }
    }

    private fun loadFromPrefs() {
        val raw = prefs.getString("list", null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val winners = mutableListOf<String>()
                o.optJSONArray("winners")?.let { w -> for (j in 0 until w.length()) winners.add(w.getString(j)) }
                val parts = Collections.synchronizedSet(mutableSetOf<String>())
                o.optJSONArray("participants")?.let { p -> for (j in 0 until p.length()) parts.add(p.getString(j)) }
                val g = Giveaway(
                    id = o.getString("id"),
                    channelId = o.getString("channelId"),
                    messageId = o.optString("messageId").ifEmpty { null },
                    hostId = o.optString("hostId"),
                    prize = o.getString("prize"),
                    description = o.optString("description"),
                    winnerCount = o.getInt("winnerCount"),
                    endTimeSec = o.getLong("endTimeSec"),
                    ended = o.optBoolean("ended", false),
                    winners = winners,
                    participants = parts
                )
                giveaways[g.id] = g
            }
        } catch (_: Exception) {}
    }
}
