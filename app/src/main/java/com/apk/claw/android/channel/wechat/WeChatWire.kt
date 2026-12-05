package com.apk.claw.android.channel.wechat

import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

class WeChatApiException(val http: Int = 200, val ret: Int = 0, val code: Int = 0) :
    IOException("WeChat HTTP=$http ret=$ret errcode=$code") {
    val authenticationRequired get() = http == 401 || http == 403 || ret == SESSION_EXPIRED_ERRCODE || code == SESSION_EXPIRED_ERRCODE
}

object WeChatWire {
    val gson = GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create()
    fun envelope(fields: Map<String, Any>) = gson.toJson(fields + ("base_info" to mapOf("channel_version" to CHANNEL_VERSION, "bot_agent" to "XCLAW/0.5.2")))
    fun check(raw: String) {
        val value = JsonParser.parseString(raw).asJsonObject
        val ret = value.get("ret")?.asInt ?: 0
        val code = value.get("errcode")?.asInt ?: 0
        if (ret != 0 || code != 0) throw WeChatApiException(ret = ret, code = code)
    }
    fun updates(raw: String, cursor: String): GetUpdatesResp {
        val value = JsonParser.parseString(raw).asJsonObject
        val messages = value.getAsJsonArray("msgs")?.mapNotNull { element ->
            val obj = element.asJsonObject
            if (obj.get("from_user_id")?.asString.isNullOrBlank()) null
            else {
                val rawId = obj.get("message_id")?.takeUnless { it.isJsonNull }?.asString
                val safe = obj.deepCopy().apply { remove("message_id") }
                gson.fromJson(safe, WeChatMessage::class.java).copy(messageId = rawId?.toLongOrNull(), messageKey = rawId)
            }
        }.orEmpty()
        return GetUpdatesResp(value.get("ret")?.asInt ?: 0, value.get("errcode")?.asInt,
            null, messages, value.get("get_updates_buf")?.asString ?: cursor, value.get("longpolling_timeout_ms")?.asLong)
    }
}

/** Routing carries stable recipient/event identity. Reply credentials never become message IDs. */
object WeChatRoutes {
    private data class Route(val account: String, val user: String, val event: String)
    fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    fun account(token: String) = digest(token)
    fun message(account: String, msg: WeChatMessage, fallback: String = ""): String {
        require(msg.fromUserId.isNotBlank())
        val event = when {
            msg.messageKey?.matches(Regex("[1-9][0-9]{0,30}")) == true -> "id:${msg.messageKey}"
            (msg.messageId ?: 0) > 0 -> "id:${msg.messageId}"
            !msg.clientId.isNullOrBlank() -> "client:${msg.clientId}"
            (msg.createTimeMs ?: 0) > 0 -> "time:${msg.createTimeMs}:${msg.seq}:${digest(WeChatWire.gson.toJson(msg.copy(contextToken = null)))}"
            else -> "batch:" + digest(fallback + WeChatWire.gson.toJson(msg.copy(contextToken = null)))
        }
        return "wx2." + Base64.getUrlEncoder().withoutPadding().encodeToString(WeChatWire.gson.toJson(Route(account, msg.fromUserId, event)).toByteArray())
    }
    fun recipient(route: String, account: String): String? = runCatching {
        if (!route.startsWith("wx2.") || route.length > 16000) return null
        val decoded = WeChatWire.gson.fromJson(String(Base64.getUrlDecoder().decode(route.removePrefix("wx2."))), Route::class.java)
        decoded.user.takeIf { decoded.account == account && it.isNotBlank() }
    }.getOrNull()
}
