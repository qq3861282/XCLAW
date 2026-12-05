package com.apk.claw.android.channel.feishu

import java.security.MessageDigest
import java.util.Base64

/** Trusted SDK metadata, independent of the changing message ID used for replies. */
object FeishuRoutes {
    data class Route(val account: String, val chat: String, val sender: String, val message: String) {
        val conversation: String get() = digest("$account\u0000$chat\u0000$sender")
    }
    fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }
    fun encode(account: String, chat: String, sender: String, message: String): String {
        require(listOf(account, chat, sender, message).all { it.isNotBlank() && !it.contains('\u0000') })
        return "feishu-v1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(
            listOf(digest(account), chat, sender, message).joinToString("\u0000").toByteArray())
    }
    fun parse(value: String): Route? = try {
        if (!value.startsWith("feishu-v1:")) null else {
            val p = String(Base64.getUrlDecoder().decode(value.removePrefix("feishu-v1:"))).split('\u0000')
            if (p.size != 4 || p.any { it.isBlank() } || !p[0].matches(Regex("[a-f0-9]{64}"))) null
            else Route(p[0], p[1], p[2], p[3])
        }
    } catch (_: Exception) { null }
    fun replyMessage(value: String) = parse(value)?.message ?: value
}
