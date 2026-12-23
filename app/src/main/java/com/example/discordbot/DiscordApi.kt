package com.example.discordbot

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class DiscordApi(
    private val client: OkHttpClient,
    private val botToken: String,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit
) {
    var botUserId: String = ""
    var botAppId: String = ""
    var botDisplayName: String = ""
    var botAvatarUrl: String = ""
    var giveawayManager: GiveawayManager? = null

    fun updateProfile(newUsername: String?, avatarDataUri: String?, onSuccess: (String, String) -> Unit) {
        scope.launch {
            val payload = JSONObject()
            if (!newUsername.isNullOrEmpty()) payload.put("username", newUsername)
            if (!avatarDataUri.isNullOrEmpty()) payload.put("avatar", avatarDataUri)
            val resp = patchJson("https://discord.com/api/v10/users/@me", payload)
            if (!resp.isNullOrEmpty()) {
                val u = JSONObject(resp)
                val name = u.optString("username", "")
                val uid = u.optString("id", botUserId)
                val av = u.optString("avatar", "")
                val avUrl = if (av.isNotEmpty()) "https://cdn.discordapp.com/avatars/$uid/$av.png" else ""
                if (name.isNotEmpty()) botDisplayName = name
                if (avUrl.isNotEmpty()) botAvatarUrl = avUrl
                onSuccess(name, avUrl)
                log("✨ 已成功更新機器人資料！名稱：$name")
            }
        }
    }

    fun handleInteraction(data: JSONObject) {
        if (data.optInt("type") != 3) return
        val id = data.optString("id")
        val token = data.optString("token")
        val guildId = data.optString("guild_id")
        val channelId = data.optString("channel_id")
        val customId = data.optJSONObject("data")?.optString("custom_id") ?: return
        val member = data.optJSONObject("member")
        val userObj = member?.optJSONObject("user") ?: data.optJSONObject("user") ?: return
        val userId = userObj.optString("id")
        val username = userObj.optString("username", "user")

        scope.launch {
            if (giveawayManager?.handleInteraction(customId, id, token, userId, username, member) == true) {
                return@launch
            }
            when {
                customId.startsWith("ticket_open:") -> {
                    val supportRoleId = customId.removePrefix("ticket_open:")
                    deferInteraction(id, token, true)
                    createTicketChannel(token, guildId, userId, username, supportRoleId)
                }
                customId == "ticket_close" -> {
                    deferInteraction(id, token, false)
                    editOriginalReply(token, "🔒 此工單將於 3 秒後關閉並刪除頻道...")
                    log("🎫 $username 關閉了工單頻道 ($channelId)")
                    delay(3000)
                    deleteChannel(channelId)
                }
                customId.startsWith("role_toggle:") -> {
                    val roleId = customId.removePrefix("role_toggle:")
                    deferInteraction(id, token, true)
                    toggleMemberRole(token, guildId, userId, username, roleId, member)
                }
            }
        }
    }

    fun sendMessage(channelId: String, message: String) {
        scope.launch {
            postJson("https://discord.com/api/v10/channels/$channelId/messages", JSONObject().put("content", message))
            log("📤 已發送訊息到頻道 $channelId")
        }
    }

    fun sendTicketPanel(channelId: String, title: String, supportRoleId: String) {
        scope.launch {
            val embed = JSONObject()
                .put("title", title)
                .put("description", "需要協助或聯繫管理員嗎？\n請點擊下方按鈕建立專屬私密工單頻道。")
                .put("color", 0x00F5D4)
            val btn = JSONObject().put("type", 2).put("style", 1).put("label", "📩 建立工單 / 開單").put("custom_id", "ticket_open:$supportRoleId")
            val payload = JSONObject()
                .put("embeds", JSONArray().put(embed))
                .put("components", JSONArray().put(JSONObject().put("type", 1).put("components", JSONArray().put(btn))))
            postJson("https://discord.com/api/v10/channels/$channelId/messages", payload)
            log("🎫 已發送開單面板到頻道 $channelId")
        }
    }

    private fun createTicketChannel(token: String, guildId: String, userId: String, username: String, supportRoleId: String) {
        val safeName = username.lowercase().replace(Regex("[^a-z0-9_-]"), "").ifEmpty { userId.takeLast(4) }
        val overwrites = JSONArray()
            .put(JSONObject().put("id", guildId).put("type", 0).put("allow", "0").put("deny", "1024"))
            .put(JSONObject().put("id", userId).put("type", 1).put("allow", "68608").put("deny", "0"))
            .put(JSONObject().put("id", botUserId).put("type", 1).put("allow", "68608").put("deny", "0"))
        if (supportRoleId.isNotEmpty()) {
            overwrites.put(JSONObject().put("id", supportRoleId).put("type", 0).put("allow", "68608").put("deny", "0"))
        }

        val payload = JSONObject().put("name", "ticket-$safeName").put("type", 0).put("permission_overwrites", overwrites)
        val respStr = postJson("https://discord.com/api/v10/guilds/$guildId/channels", payload)
        if (respStr.isNullOrEmpty()) {
            editOriginalReply(token, "⚠️ 建立工單失敗，請確認機器人擁有「管理頻道」權限！")
            return
        }

        val newChannelId = JSONObject(respStr).getString("id")
        editOriginalReply(token, "✅ 已為你建立工單：<#$newChannelId>")
        log("🎫 已為 $username 建立工單頻道 ticket-$safeName")

        val roleMention = if (supportRoleId.isNotEmpty()) " <@&$supportRoleId>" else ""
        val embed = JSONObject()
            .put("title", "🎫 歡迎來到專屬工單")
            .put("description", "你好 <@$userId>，請直接在此說明你的問題，管理員將會盡快回覆你。\n問題解決後請點擊下方按鈕關閉工單。")
            .put("color", 0x5865F2)
        val closeBtn = JSONObject().put("type", 2).put("style", 4).put("label", "🔒 關閉工單").put("custom_id", "ticket_close")
        val msgPayload = JSONObject()
            .put("content", "<@$userId>$roleMention")
            .put("embeds", JSONArray().put(embed))
            .put("components", JSONArray().put(JSONObject().put("type", 1).put("components", JSONArray().put(closeBtn))))
        postJson("https://discord.com/api/v10/channels/$newChannelId/messages", msgPayload)
    }

    fun sendRolePanel(channelId: String, title: String, roles: List<Pair<String, String>>) {
        scope.launch {
            val chResp = getJson("https://discord.com/api/v10/channels/$channelId")
            val guildId = chResp?.let { JSONObject(it).optString("guild_id") } ?: ""
            val guildRoles = if (guildId.isNotEmpty()) {
                getJson("https://discord.com/api/v10/guilds/$guildId/roles")?.let { JSONArray(it) }
            } else null

            val buttons = JSONArray()
            roles.take(5).forEach { (input, label) ->
                val clean = input.trim().removePrefix("@")
                var resolvedId = if (clean.all { it.isDigit() } && clean.length >= 15) clean else ""
                if (resolvedId.isEmpty() && guildRoles != null) {
                    for (i in 0 until guildRoles.length()) {
                        val r = guildRoles.getJSONObject(i)
                        if (r.optString("name").equals(clean, ignoreCase = true)) {
                            resolvedId = r.getString("id")
                            break
                        }
                    }
                }
                if (resolvedId.isNotEmpty()) {
                    buttons.put(JSONObject().put("type", 2).put("style", 1).put("label", label).put("custom_id", "role_toggle:$resolvedId"))
                } else {
                    log("⚠️ 找不到身分組「$clean」，已略過")
                }
            }

            if (buttons.length() == 0) {
                log("❌ 找不到任何符合的身分組，無法發送面板")
                return@launch
            }

            val embed = JSONObject()
                .put("title", title)
                .put("description", "點擊下方按鈕即可領取身分組；若已擁有，再次點擊可移除。")
                .put("color", 0x57F287)
            val payload = JSONObject()
                .put("embeds", JSONArray().put(embed))
                .put("components", JSONArray().put(JSONObject().put("type", 1).put("components", buttons)))
            postJson("https://discord.com/api/v10/channels/$channelId/messages", payload)
            log("🏷️ 已發送領身分面板到頻道 $channelId")
        }
    }

    private fun toggleMemberRole(token: String, guildId: String, userId: String, username: String, roleId: String, member: JSONObject?) {
        val currentRoles = member?.optJSONArray("roles")
        var hasRole = false
        if (currentRoles != null) {
            for (i in 0 until currentRoles.length()) {
                if (currentRoles.optString(i) == roleId) {
                    hasRole = true
                    break
                }
            }
        }
        val url = "https://discord.com/api/v10/guilds/$guildId/members/$userId/roles/$roleId"
        val rb = Request.Builder().url(url).addHeader("Authorization", "Bot $botToken")
        val req = if (hasRole) rb.delete().build() else rb.put("".toRequestBody(null)).build()
        try {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    if (hasRole) {
                        log("🏷️ 已移除 $username 的身分組 ($roleId)")
                        editOriginalReply(token, "🗑️ 已為你移除身分組 <@&$roleId>")
                    } else {
                        log("🏷️ 已發放身分組 ($roleId) 給 $username")
                        editOriginalReply(token, "✅ 已為你領取身分組 <@&$roleId>")
                    }
                } else {
                    log("⚠️ 操作身分組失敗 (${resp.code})")
                    editOriginalReply(token, "⚠️ 操作失敗 (${resp.code})，請確認機器人擁有「管理身分組」權限，且位置高於目標身分組！")
                }
            }
        } catch (e: Exception) {
            editOriginalReply(token, "⚠️ 網路錯誤：${e.message}")
        }
    }

    fun replyInteraction(id: String, token: String, content: String, ephemeral: Boolean) {
        val data = JSONObject().put("content", content)
        if (ephemeral) data.put("flags", 64)
        postJson("https://discord.com/api/v10/interactions/$id/$token/callback", JSONObject().put("type", 4).put("data", data), false)
    }

    fun deferInteraction(id: String, token: String, ephemeral: Boolean) {
        val data = JSONObject()
        if (ephemeral) data.put("flags", 64)
        postJson("https://discord.com/api/v10/interactions/$id/$token/callback", JSONObject().put("type", 5).put("data", data), false)
    }

    fun editOriginalReply(token: String, content: String) {
        patchJson("https://discord.com/api/v10/webhooks/$botAppId/$token/messages/@original", JSONObject().put("content", content), false)
    }

    fun getJson(url: String): String? {
        val req = Request.Builder().url(url).addHeader("Authorization", "Bot $botToken").get().build()
        return executeCall(req)
    }

    fun postJson(url: String, json: JSONObject, withAuth: Boolean = true): String? {
        val body = json.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val b = Request.Builder().url(url).post(body)
        if (withAuth) b.addHeader("Authorization", "Bot $botToken")
        return executeCall(b.build())
    }

    fun patchJson(url: String, json: JSONObject, withAuth: Boolean = true): String? {
        val body = json.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val b = Request.Builder().url(url).patch(body)
        if (withAuth) b.addHeader("Authorization", "Bot $botToken")
        return executeCall(b.build())
    }

    private fun deleteChannel(channelId: String) {
        val req = Request.Builder().url("https://discord.com/api/v10/channels/$channelId").addHeader("Authorization", "Bot $botToken").delete().build()
        executeCall(req)
    }

    private fun executeCall(req: Request): String? {
        for (attempt in 1..3) {
            try {
                client.newCall(req).execute().use { resp ->
                    val respBody = resp.body?.string()
                    if (resp.isSuccessful) return respBody ?: ""
                    if (resp.code in listOf(502, 503, 504) && attempt < 3) {
                        log("⚠️ 網路忙線 (${resp.code})，自動重試 ($attempt/3)...")
                    } else {
                        log("⚠️ API 錯誤 (${resp.code}): $respBody")
                        return null
                    }
                }
            } catch (e: Exception) {
                if (attempt < 3) {
                    log("⚠️ 連線波動，自動重試 ($attempt/3)...")
                } else {
                    log("⚠️ 請求異常：${e.message}")
                    return null
                }
            }
            try { Thread.sleep(500L * attempt) } catch (_: InterruptedException) {}
        }
        return null
    }
}
