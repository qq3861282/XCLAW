package com.apk.claw.android.channel.wechat

import com.apk.claw.android.channel.Channel
import com.apk.claw.android.channel.ChannelHandler
import com.apk.claw.android.channel.ChannelManager
import com.apk.claw.android.utils.KVUtils
import com.apk.claw.android.ClawApplication
import com.google.gson.Gson
import kotlinx.coroutines.*
import java.io.File

/** Stable message/recipient routing, one poller per binding, and current reply credentials. */
class WeChatChannelHandler(
    private val scope: CoroutineScope,
    private var botToken: String,
    private var apiBaseUrl: String,
    private val diagnostics: Boolean = true
) : ChannelHandler {
    override val channel = Channel.WECHAT
    @Volatile private var monitor: WeChatMonitor? = null
    @Volatile private var apiClient = WeChatApiClient()
    @Volatile private var lastFromUserId: String? = null
    @Volatile private var generation = 0L
    @Volatile private var lastSendError = ""
    @Volatile private var lastSendAt = 0L
    @Volatile private var registrationError = ""
    @Volatile private var registeredAt = 0L
    @Volatile private var latestHealth = WeChatHealth("STOPPED")
    private var jobs = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private val buffer = mutableListOf<String>()
    private var bufferUser: String? = null
    private var flushJob: Job? = null
    private val accountId get() = WeChatRoutes.account(botToken)
    override fun isConnected() = monitor?.connected() == true && !WeChatApiClient.isSessionPaused(accountId)
    override fun needsReconnect() = botToken.isNotBlank() && apiBaseUrl.isNotBlank() && monitor?.running() != true
    fun health() = latestHealth.copy(state = if (WeChatApiClient.isSessionPaused(accountId)) "AUTH_REQUIRED" else latestHealth.state,
        lastError = lastSendError.ifBlank { registrationError.ifBlank { latestHealth.lastError } })

    @Synchronized override fun init() {
        if (botToken.isBlank() || apiBaseUrl.isBlank()) return
        if (monitor?.running() == true) return
        monitor?.close(); apiClient.cancelRequests(); jobs.cancel()
        if (monitor != null && diagnostics) runCatching { WeChatFinalResults.instance.release(accountId) }
        val run = ++generation
        val account = accountId
        val legacy = botToken.substringBefore(":").ifEmpty { "default" }
        WeChatInbound.restoreContextTokens(account, legacy)
        if (diagnostics && KVUtils.getString("FINAL_OUTBOX_052:$account").isBlank()) {
            runCatching {
                val saved = com.apk.claw.android.agent.runtime.TaskRepository.get().loadSession()
                if (saved != null && saved.channel == Channel.WECHAT.name && !saved.active && saved.outcome.isNotBlank() &&
                    System.currentTimeMillis() - saved.request.startedAt < 7L * 86400_000) {
                    resolveToUserId(saved.messageId)?.let { user ->
                        WeChatFinalResults.instance.enqueue(account, user, "recovered:${saved.request.id}", "上次任务结束结果补报：\n${saved.outcome}")
                    }
                }
                KVUtils.putString("FINAL_OUTBOX_052:$account", "1"); KVUtils.sync()
            }
        }
        val client = WeChatApiClient(apiBaseUrl, botToken)
        apiClient = client
        jobs = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        val owner = KVUtils.getString("WECHAT_CURSOR_OWNER")
        val cursorKey = "WECHAT_CURSOR_V2:$account"
        val cursor = KVUtils.getString(cursorKey).ifBlank { if (owner.isBlank() || owner == account) KVUtils.getWechatUpdatesCursor() else "" }
        KVUtils.putString("WECHAT_CURSOR_OWNER", account)
        monitor = WeChatMonitor(account, cursor, client::getUpdates, client::cancelRequests,
            deliver = { msg, batch -> if (generation == run) processInboundMessage(msg, batch) },
            checkpoint = { value -> if (generation == run) { KVUtils.putString(cursorKey, value); KVUtils.setWechatUpdatesCursor(value); KVUtils.sync() } },
            healthChanged = { value -> if (generation == run) {
                latestHealth = value; persistHealth()
                if (value.state == "CONNECTED") drainFinals()
            } },
            startup = {
                try { client.notifyStart(); registrationError = ""; registeredAt = System.currentTimeMillis(); persistHealth() }
                catch (e: Exception) { registrationError = if (e is WeChatApiException) e.message.orEmpty() else e.javaClass.simpleName; persistHealth(); throw e }
            })
        monitor!!.start()
    }

    private fun processInboundMessage(msg: WeChatMessage, batch: String) {
        if (msg.fromUserId.isBlank() || msg.messageType == MessageType.BOT) return
        msg.contextToken?.takeIf { it.isNotBlank() }?.let { WeChatInbound.setContextToken(accountId, msg.fromUserId, it) }
        val body = WeChatInbound.bodyFromItemList(msg.itemList)
        if (body.isBlank()) return
        lastFromUserId = msg.fromUserId
        drainFinals(msg.fromUserId, fresh = true)
        ChannelManager.dispatchMessage(channel, body, WeChatRoutes.message(accountId, msg, batch))
    }

    @Synchronized override fun disconnect() {
        generation++
        val old = monitor; monitor = null
        old?.close(); apiClient.cancelRequests()
        // Finish the old stop notification before a replacement can announce itself online.
        if (old != null) runCatching { WeChatApiClient(apiBaseUrl, botToken).notifyStop() }
        jobs.cancel()
        if (diagnostics) runCatching { WeChatFinalResults.instance.release(accountId) }
        synchronized(buffer) { buffer.clear(); bufferUser = null; flushJob = null }
        latestHealth = WeChatHealth("STOPPED"); persistHealth()
        // Credentials, cursor and task routing survive reconnect. Never clear another worker's cache.
    }
    @Synchronized override fun reinitFromStorage() {
        disconnect()
        botToken = KVUtils.getWechatBotToken(); apiBaseUrl = KVUtils.getWechatApiBaseUrl()
        lastFromUserId = null; lastSendError = ""
        init()
    }
    override fun flushMessages() = flush()
    override fun sendFinalResult(content: String, messageID: String, taskId: String) {
        val user = resolveToUserId(messageID) ?: throw java.io.IOException("Final reply target unavailable")
        WeChatFinalResults.instance.enqueue(accountId, user, taskId, content)
        drainFinals(user)
    }
    private fun drainFinals(user: String? = null, fresh: Boolean = false) {
        if (!diagnostics || WeChatApiClient.isSessionPaused(accountId)) return
        val run = generation; val client = apiClient; val account = accountId
        runCatching { WeChatFinalResults.instance.claim(account, user, fresh) }.getOrElse {
            lastSendError = "final-result storage: ${it.javaClass.simpleName}"; return
        }.forEach { entry -> jobs.launch {
            try {
                check(generation == run) { "Channel restarted" }
                val token = WeChatInbound.getContextToken(account, entry.user)
                    ?: throw MissingFinalContext()
                val payload = mapOf("from_user_id" to "", "to_user_id" to entry.user,
                    "client_id" to "xclaw-final-${entry.id.take(32)}", "message_type" to MessageType.BOT,
                    "message_state" to MessageState.FINISH, "context_token" to token,
                    "item_list" to listOf(mapOf("type" to MessageItemType.TEXT,
                        "text_item" to mapOf("text" to WeChatMarkdown.markdownToPlainText(
                            if (entry.text.length <= 2800) entry.text else entry.text.take(2800) + "\n…完整结果已保存在手机任务记录中。")))))
                client.sendMessageJson(Gson().toJson(payload))
                WeChatFinalResults.instance.accepted(entry)
                if (generation == run) { lastSendAt = System.currentTimeMillis(); lastSendError = ""; persistHealth() }
            } catch (e: Exception) {
                val wait = e is MissingFinalContext || (e is WeChatApiException && (e.ret == -2 || e.code == -2 || e.authenticationRequired))
                WeChatFinalResults.instance.failed(entry, wait)
                if (generation == run) {
                    if (e is WeChatApiException && e.authenticationRequired) WeChatApiClient.pauseSession(account)
                    lastSendError = if (e is WeChatApiException) e.message.orEmpty() else e.javaClass.simpleName
                    persistHealth()
                }
            }
        } }
    }
    private class MissingFinalContext : java.io.IOException()
    private fun flush() {
        val contents: List<String>; val user: String
        synchronized(buffer) {
            if (buffer.isEmpty()) return
            user = bufferUser ?: return
            contents = buffer.toList(); buffer.clear(); bufferUser = null
            flushJob?.cancel(); flushJob = null
        }
        val text = contents.joinToString("\n\n---\n\n") { WeChatMarkdown.markdownToPlainText(it) }
        launchSend(user) { client, token -> WeChatSender.sendRawText(client, user, text, token) }
    }
    override fun sendMessage(content: String, messageID: String) {
        val user = resolveToUserId(messageID) ?: return
        synchronized(buffer) {
            if (bufferUser != null && bufferUser != user) flush()
            bufferUser = user; buffer.add(content)
            if (flushJob == null) flushJob = jobs.launch { delay(12_000); flush() }
        }
    }
    override fun sendImage(imageBytes: ByteArray, messageID: String) {
        flush(); val user = resolveToUserId(messageID) ?: return
        launchSend(user) { client, token -> WeChatSender.sendImage(client, user, imageBytes, token) }
    }
    override fun sendFile(file: File, messageID: String) {
        flush(); val user = resolveToUserId(messageID) ?: return
        launchSend(user) { client, token -> WeChatSender.sendMediaFile(client, user, file, token) }
    }
    private fun launchSend(user: String, operation: (WeChatApiClient, String) -> Boolean) {
        val run = generation; val client = apiClient; val account = accountId
        jobs.launch {
            try {
                if (generation != run || WeChatApiClient.isSessionPaused(account)) return@launch
                // Resolve at actual send time, not when an item enters the buffer.
                val token = WeChatInbound.getContextToken(account, user) ?: throw java.io.IOException("reply context missing; send a new WeChat message")
                check(operation(client, token)) { "WeChat API did not accept the message" }
                if (generation == run) { lastSendError = ""; lastSendAt = System.currentTimeMillis(); persistHealth() }
            } catch (e: Exception) {
                if (generation != run) return@launch
                if (e is WeChatApiException && e.authenticationRequired) WeChatApiClient.pauseSession(account)
                lastSendError = if (e is WeChatApiException) e.message.orEmpty() else e.javaClass.simpleName
                persistHealth() // No silent success and no replay with a stale token.
            }
        }
    }
    internal fun resolveToUserId(messageID: String): String? {
        if (messageID.startsWith("wx2.")) {
            val user = WeChatRoutes.recipient(messageID, accountId)
            if (user == null) { lastSendError = "reply binding changed; send a new instruction"; persistHealth() }
            return user
        }
        if (messageID.isBlank()) return lastFromUserId
        WeChatInbound.findUserIdByContextToken(accountId, messageID)?.let { return it }
        // Upgrade compatibility: only an unambiguous recipient may inherit a legacy task route.
        val key = "WECHAT_LEGACY_ROUTE:$accountId:" + WeChatRoutes.digest(messageID)
        KVUtils.getString(key).takeIf { it.isNotBlank() }?.let { return it }
        val user = WeChatInbound.cachedUsers(accountId).singleOrNull()
        if (user != null) { KVUtils.putString(key, user); return user }
        lastSendError = "reply target unavailable; send a new instruction"; persistHealth()
        return null
    }
    override fun getLastSenderId() = lastFromUserId
    override fun restoreRoutingContext(targetUserId: String) { if (targetUserId.isNotBlank()) lastFromUserId = targetUserId }
    override fun sendMessageToUser(userId: String, content: String) {
        if (userId.isNotBlank() && content.isNotBlank()) launchSend(userId) { client, token -> WeChatSender.sendText(client, userId, content, token) }
    }
    private val diagnosticLock = Any()
    private var lastRecordedEvent = ""
    private fun persistHealth() {
        if (!diagnostics) return
        synchronized(diagnosticLock) { runCatching {
            val value = mapOf("account" to accountId, "state" to health().state, "connected" to isConnected(),
                "lastPollAt" to latestHealth.lastPollAt, "polls" to latestHealth.polls, "failures" to latestHealth.failures,
                "lastError" to latestHealth.lastError, "lastSendError" to lastSendError, "lastSendAt" to lastSendAt,
                "registeredAt" to registeredAt, "registrationError" to registrationError,
                "pendingFinalResults" to runCatching { WeChatFinalResults.instance.pending(accountId) }.getOrDefault(-1),
                "updatedAt" to System.currentTimeMillis())
            File(ClawApplication.instance.filesDir, "wechat-channel-health.json").writeText(Gson().toJson(value))
            val event = "${health().state}:${latestHealth.failures}:$lastSendError:$lastSendAt"
            if (event != lastRecordedEvent) {
                val trail = File(ClawApplication.instance.filesDir, "wechat-channel-events.jsonl")
                if (trail.exists() && trail.length() > 64_000) trail.writeText(trail.readLines().takeLast(100).joinToString("\n", postfix = "\n"))
                trail.appendText(Gson().toJson(value) + "\n")
                lastRecordedEvent = event
            }
        } }
    }
}
