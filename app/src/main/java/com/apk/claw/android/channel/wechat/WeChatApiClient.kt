package com.apk.claw.android.channel.wechat

import com.apk.claw.android.utils.XLog
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

/**
 * 微信 iLink Bot API 客户端。
 * 严格对应官方 @tencent-weixin/openclaw-weixin@1.0.2 的 src/api/api.ts + src/api/session-guard.ts
 */
class WeChatApiClient(
    private var baseUrl: String = DEFAULT_BASE_URL,
    private var botToken: String = ""
) {

    companion object {
        private const val TAG = "WeChatApiClient"
        private val JSON_MEDIA = "application/json".toMediaTypeOrNull()

        // ==================== Session Guard (session-guard.ts) ====================
        private const val SESSION_PAUSE_DURATION_MS = 60 * 60 * 1000L
        private val pauseUntilMap = ConcurrentHashMap<String, Long>()

        fun pauseSession(accountId: String) {
            val until = System.currentTimeMillis() + SESSION_PAUSE_DURATION_MS
            pauseUntilMap[accountId] = until
            XLog.w(TAG, "session paused: accountId=$accountId, until=${until}, duration=${SESSION_PAUSE_DURATION_MS / 1000}s")
        }

        fun isSessionPaused(accountId: String): Boolean {
            val until = pauseUntilMap[accountId] ?: return false
            if (System.currentTimeMillis() >= until) {
                pauseUntilMap.remove(accountId)
                return false
            }
            return true
        }

        fun getRemainingPauseMs(accountId: String): Long {
            val until = pauseUntilMap[accountId] ?: return 0
            val remaining = until - System.currentTimeMillis()
            if (remaining <= 0) {
                pauseUntilMap.remove(accountId)
                return 0
            }
            return remaining
        }
    }

    fun setBotToken(token: String) { this.botToken = token }
    fun setBaseUrl(url: String) { this.baseUrl = url }

    // ==================== HTTP 客户端 (api.ts DEFAULT_*_TIMEOUT_MS) ====================

    /** 长轮询用（getUpdates/QR poll：SDK 超时 35s，readTimeout 留 5s 余量） */
    private val longPollClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)  // 35s server hold + 5s buffer
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(45, TimeUnit.SECONDS)
        .build()

    /** 普通 API 用（sendMessage、getUploadUrl） */
    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(45, TimeUnit.SECONDS)
        .build()

    /** 轻量 API 用（getConfig、sendTyping） */
    private val configClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(30, TimeUnit.SECONDS)
        .build()

    // ==================== 请求构建 (api.ts buildHeaders + apiFetch) ====================

    /**
     * X-WECHAT-UIN: random uint32 → decimal string → base64
     * 对应 SDK 的 randomWechatUin()
     */
    private fun randomWechatUin(): String {
        val bytes = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val uint32 = ((bytes[0].toLong() and 0xFF) shl 24) or
                ((bytes[1].toLong() and 0xFF) shl 16) or
                ((bytes[2].toLong() and 0xFF) shl 8) or
                (bytes[3].toLong() and 0xFF)
        return java.util.Base64.getEncoder().encodeToString(uint32.toString().toByteArray(Charsets.UTF_8))
    }

    private fun buildApiRequest(endpoint: String, body: String, client: OkHttpClient): Pair<Request, OkHttpClient> {
        val url = if (baseUrl.endsWith("/")) "$baseUrl$endpoint" else "$baseUrl/$endpoint"
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val builder = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("AuthorizationType", "ilink_bot_token")
            .addHeader("Content-Length", bodyBytes.size.toString())
            .addHeader("X-WECHAT-UIN", randomWechatUin())
            .addHeader("iLink-App-Id", "bot")
            .addHeader("iLink-App-ClientVersion", "131073") // SDK wire compatibility baseline 2.0.1
            .post(bodyBytes.toRequestBody(JSON_MEDIA))

        if (botToken.isNotEmpty()) {
            builder.addHeader("Authorization", "Bearer $botToken")
        }

        return builder.build() to client
    }

    /**
     * 通用 API POST 请求。返回响应 body 文本。
     * 对应 SDK 的 apiFetch()
     */
    private val calls = java.util.concurrent.ConcurrentHashMap.newKeySet<okhttp3.Call>()
    private val requestLock = Any()
    @Volatile private var closed = false
    fun cancelRequests() { synchronized(requestLock) { closed = true; calls.toList().forEach { it.cancel() } } }

    private fun apiFetch(endpoint: String, body: JSONObject, client: OkHttpClient, label: String): String? =
        apiFetchRaw(endpoint, body.toString(), client)

    private fun apiFetchRaw(endpoint: String, body: String, client: OkHttpClient): String {
        val (request, http) = buildApiRequest(endpoint, body, client)
        val call = http.newCall(request)
        synchronized(requestLock) { check(!closed) { "WeChat client retired" }; calls.add(call) }
        try {
            call.execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw WeChatApiException(http = response.code)
                if (text.isBlank()) throw java.io.IOException("Empty WeChat response")
                return text
            }
        } catch (e: java.io.InterruptedIOException) {
            if (closed || Thread.currentThread().isInterrupted) throw InterruptedException("WeChat request cancelled")
            throw e // A request deadline is a recoverable network failure, not worker cancellation.
        } finally { calls.remove(call) }
    }

    fun getUpdates(getUpdatesBuf: String, timeoutMs: Long = 35_000): GetUpdatesResp? {
        val timeout = timeoutMs.coerceIn(5_000, 120_000)
        val client = longPollClient.newBuilder().readTimeout(timeout + 5000, TimeUnit.MILLISECONDS)
            .callTimeout(timeout + 20000, TimeUnit.MILLISECONDS).build()
        val raw = apiFetchRaw("ilink/bot/getupdates", WeChatWire.envelope(mapOf("get_updates_buf" to getUpdatesBuf)), client)
        return try { WeChatWire.updates(raw, getUpdatesBuf) }
        catch (_: Exception) { throw java.io.IOException("Invalid WeChat polling response") }
    }

    fun sendMessage(msgBody: JSONObject): Boolean = sendMessageJson(msgBody.toString())

    internal fun sendMessageJson(msgBody: String): Boolean {
        val message = com.google.gson.JsonParser.parseString(msgBody).asJsonObject
        val raw = apiFetchRaw("ilink/bot/sendmessage", WeChatWire.envelope(mapOf("msg" to message)), apiClient)
        try { WeChatWire.check(raw) }
        catch (e: WeChatApiException) { throw e }
        catch (_: Exception) { throw java.io.IOException("Invalid WeChat send response") }
        return true // Accepted by the API; this is not a delivery receipt from the user's app.
    }

    fun notifyStart() = notifyLifecycle("notifystart")
    fun notifyStop() = notifyLifecycle("notifystop")
    private fun notifyLifecycle(operation: String) {
        val client = configClient.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()
        val raw = apiFetchRaw("ilink/bot/msg/$operation", WeChatWire.envelope(emptyMap()), client)
        WeChatWire.check(raw)
    }

    /**
     * 获取上传 URL。
     * 对应 SDK 的 getUploadUrl()，返回 upload_param。
     */
    fun getUploadUrl(
        filekey: String, mediaType: Int, toUserId: String,
        rawsize: Int, rawfilemd5: String, filesize: Int, aeskeyHex: String
    ): String? {
        val body = JSONObject().apply {
            put("filekey", filekey)
            put("media_type", mediaType)
            put("to_user_id", toUserId)
            put("rawsize", rawsize)
            put("rawfilemd5", rawfilemd5)
            put("filesize", filesize)
            put("no_need_thumb", true)
            put("aeskey", aeskeyHex)
            put("base_info", JSONObject().put("channel_version", CHANNEL_VERSION))
        }
        val rawText = apiFetch("ilink/bot/getuploadurl", body, apiClient, "getUploadUrl")
            ?: return null
        if (rawText.isEmpty()) return null
        return try {
            val json = JSONObject(rawText)
            val ret = json.optInt("ret", 0)
            if (ret != 0) {
                XLog.w(TAG, "getUploadUrl: ret=$ret, body=$rawText")
                return null
            }
            json.optString("upload_param", "").ifEmpty { null }
        } catch (e: Exception) {
            XLog.e(TAG, "getUploadUrl: parse error", e)
            null
        }
    }

    /**
     * 获取 bot 配置（typing_ticket 等）。
     * 对应 SDK 的 getConfig()
     */
    fun getConfig(ilinkUserId: String, contextToken: String?): String? {
        val body = JSONObject().apply {
            put("ilink_user_id", ilinkUserId)
            if (contextToken != null) put("context_token", contextToken)
            put("base_info", JSONObject().put("channel_version", CHANNEL_VERSION))
        }
        val rawText = apiFetch("ilink/bot/getconfig", body, configClient, "getConfig")
            ?: return null
        return try {
            val json = JSONObject(rawText)
            json.optString("typing_ticket", "").ifEmpty { null }
        } catch (e: Exception) {
            XLog.e(TAG, "getConfig: parse error", e)
            null
        }
    }

    /**
     * 发送输入状态指示。
     * 对应 SDK 的 sendTyping()
     */
    fun sendTyping(ilinkUserId: String, typingTicket: String, status: Int = TypingStatus.TYPING) {
        val body = JSONObject().apply {
            put("ilink_user_id", ilinkUserId)
            put("typing_ticket", typingTicket)
            put("status", status)
            put("base_info", JSONObject().put("channel_version", CHANNEL_VERSION))
        }
        apiFetch("ilink/bot/sendtyping", body, configClient, "sendTyping")
    }

    // ==================== 扫码登录 (login-qr.ts) ====================

    /**
     * 获取登录二维码。
     */
    fun getQrCode(): QrCodeResult? {
        return try {
            val url = "$DEFAULT_BASE_URL/ilink/bot/get_bot_qrcode?bot_type=$DEFAULT_ILINK_BOT_TYPE"
            val request = Request.Builder().url(url).get().build()
            val response = apiClient.newCall(request).execute()
            val body = response.body?.string() ?: ""
            response.close()
            if (body.isEmpty()) return null
            val json = JSONObject(body)
            val qrcode = json.optString("qrcode", "")
            val imgContent = json.optString("qrcode_img_content", "")
            if (qrcode.isEmpty()) return null
            QrCodeResult(qrcode = qrcode, qrcodeImgContent = imgContent)
        } catch (e: Exception) {
            XLog.e(TAG, "getQrCode 异常", e)
            null
        }
    }

    /**
     * 轮询二维码扫描状态。
     * 对应 SDK 的 pollQRStatus()，长轮询接口。
     */
    fun pollQrCodeStatus(qrcode: String): AuthResult? {
        return try {
            val url = "$DEFAULT_BASE_URL/ilink/bot/get_qrcode_status?qrcode=$qrcode"
            val request = Request.Builder()
                .url(url)
                .addHeader("iLink-App-ClientVersion", "1")
                .get()
                .build()
            val response = longPollClient.newCall(request).execute()
            val body = response.body?.string() ?: ""
            response.close()
            if (body.isEmpty()) return null
            val json = JSONObject(body)
            val status = json.optString("status", "")
            XLog.d(TAG, "QR status: $status")
            if (status == "confirmed") {
                AuthResult(
                    botToken = json.getString("bot_token"),
                    baseUrl = json.optString("baseurl", DEFAULT_BASE_URL),
                    botId = json.optString("ilink_bot_id", "").ifEmpty { null },
                    userId = json.optString("ilink_user_id", "").ifEmpty { null }
                )
            } else null
        } catch (_: java.net.SocketTimeoutException) {
            XLog.d(TAG, "QR poll timeout, retrying")
            null
        } catch (e: Exception) {
            XLog.e(TAG, "pollQrCodeStatus 异常", e)
            null
        }
    }
}
