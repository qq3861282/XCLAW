package com.apk.claw.android.agent.runtime

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.apk.claw.android.ClawApplication
import com.apk.claw.android.agent.AgentConfig
import com.apk.claw.android.tool.ToolRegistry
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import fi.iki.elonen.NanoHTTPD
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.FilterInputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor

/** Real Claude Code in Termux/Ubuntu. The APK remains the sole guarded phone executor. */
class PhoneCliGateway(private val config: AgentConfig, private val request: TaskRequest,
    private val decisionTimeoutMillis: Long = 100_000L,
    private val toolAllowList: Set<String>? = null,
    private val testLauncher: ((Map<String, Any>) -> Unit)? = null) : DecisionGateway {
    private val gson = Gson()
    @Volatile private var capability = newCapability()
    private val cancelled = AtomicBoolean(false)
    private val finishing = AtomicBoolean(false)
    @Volatile private var controllerExited = CountDownLatch(1)
    private var controllerRunId = java.util.UUID.randomUUID().toString()
    private var controllerActions = 0
    private var emptyControllerExits = 0
    private var timeoutRecoveries = 0
    private val stateLock = Any()
    private data class Envelope(val runId: String, val step: Step)
    private val commands = LinkedBlockingQueue<Envelope>()
    private val pending = AtomicReference<Command?>()
    private val calls = java.util.concurrent.ConcurrentHashMap.newKeySet<Call>()
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    @Volatile private var observation: Observation? = null
    @Volatile private var started = false
    private val server = Bridge()
    private val handlers = java.util.concurrent.ConcurrentHashMap.newKeySet<NanoHTTPD.ClientHandler>()
    private val workers = ThreadPoolExecutor(8, 8, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(64),
        java.util.concurrent.ThreadFactory { task -> Thread(task, "PhoneBridgeWorker").apply { isDaemon = true } })
    init {
        // Android launch optimizations can delay native thread creation in a background
        // app. Keep existing workers ready for heartbeats, API streams and tool receipts.
        server.setAsyncRunner(object : NanoHTTPD.AsyncRunner {
            override fun exec(handler: NanoHTTPD.ClientHandler) {
                handlers.add(handler)
                try { workers.execute(handler) }
                catch (_: java.util.concurrent.RejectedExecutionException) { handler.close(); handlers.remove(handler) }
            }
            override fun closed(handler: NanoHTTPD.ClientHandler) { handlers.remove(handler) }
            override fun closeAll() {
                handlers.toList().forEach { it.close() }; handlers.clear(); workers.shutdownNow()
            }
        })
    }
    private sealed interface Step
    private class Command(val name: String, val parameters: Map<String, Any>) : Step {
        val result = CompletableFuture<Map<String, Any>>()
    }
    private class Failure(val message: String) : Step
    private class Completed(val message: String) : Step

    override fun decide(observation: Observation): ActionDecision {
        check(!cancelled.get()) { "Claude Code 会话已停止" }
        this.observation = observation
        if (!started) {
            workers.prestartAllCoreThreads()
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            started = true
            launchTermux()
        }
        while (!cancelled.get()) {
            val remaining = if (request.deadlineAt > 0) request.deadlineAt - System.currentTimeMillis() else decisionTimeoutMillis
            if (remaining <= 0) return ActionDecision("wait", mapOf("duration_ms" to 0))
            val envelope = commands.poll(remaining.coerceIn(1, decisionTimeoutMillis), TimeUnit.MILLISECONDS)
            if (envelope != null && envelope.runId != controllerRunId) continue
            when (val step = envelope?.step) {
                is Command -> { controllerActions++; timeoutRecoveries = 0; return ActionDecision(step.name, step.parameters) }
                is Completed -> {
                    if (!request.shouldContinue(System.currentTimeMillis())) return ActionDecision("finish", mapOf("summary" to step.message))
                    emptyControllerExits = if (controllerActions == 0) emptyControllerExits + 1 else 0
                    check(emptyControllerExits < 3) { "规划会话连续退出且没有执行动作，任务遇到阻塞。" }
                    // A planner segment ending is not the user's stopping condition. Resume the
                    // same logical task, with a new capability so retired controllers cannot act.
                    restartPlanner("规划分段交接；逻辑任务、时限和执行记录保持。")
                }
                is Failure -> error(step.message)
                else -> {
                    if (!request.continuous) error("手机 Claude Code 等待超时；没有重放动作。")
                    synchronized(stateLock) {
                        // A command racing the poll deadline must be delivered, never discarded or replayed.
                        if (pending.get() != null || commands.isNotEmpty()) return@synchronized
                        check(timeoutRecoveries < 3) { "规划连续三次恢复仍无响应，已停止；请检查网络、模型接口或 Termux。" }
                        timeoutRecoveries++
                        restartPlanner("等待规划超时，已撤销旧规划权限并重新读屏恢复；没有重放动作。")
                    }
                }
            }
        }
        error("Claude Code 会话已停止")
    }

    private fun restartPlanner(reason: String) {
        synchronized(stateLock) {
            check(pending.get() == null) { "存在未完成动作，不能重启规划" }
            capability = newCapability(); controllerRunId = java.util.UUID.randomUUID().toString()
            controllerExited = CountDownLatch(1); controllerActions = 0
            calls.toList().forEach { it.cancel() }
            val fresh = com.apk.claw.android.service.ClawAccessibilityService.getInstance()?.getScreenTree()
            observation = observation?.copy(screen = fresh ?: observation!!.screen,
                taskFacts = TaskRepository.get().taskFacts(request.id), receipts = TaskRepository.get().recentReceipts(request.id),
                imageBase64 = null, stoppingRule = request.stoppingRule(System.currentTimeMillis()))
            TaskRepository.get().event(request.id, "planner_restart", reason)
            launchTermux(freshSession = true)
        }
    }

    override fun executed(receipt: ExecutedToolReceipt, screen: String, imageBase64: String?) {
        val command = pending.getAndSet(null) ?: return
        check(command.name == receipt.name) { "CLI action receipt mismatch" }
        command.result.complete(buildMap {
            put("failed", receipt.failed); put("tool", receipt.name); put("result", receipt.result)
            put("currentScreen", screen); put("taskId", request.id)
            put("taskControl", mapOf("stopMode" to request.stopMode.name, "deadlineAt" to request.deadlineAt,
                "stoppingRule" to request.stoppingRule(System.currentTimeMillis()), "taskType" to request.taskType.name))
            if (imageBase64 != null) { put("imageBase64", imageBase64); put("imageMimeType", "image/png") }
        })
    }

    override fun finished(status: String, message: String) {
        finishing.set(true)
        if (status == "completed") {
            // Allow the last MCP result and CLI transcript to finish saving before revoking the bridge.
            try { controllerExited.await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
    }

    private fun launchTermux(freshSession: Boolean = false) {
        val context = ClawApplication.instance
        check(ContextCompat.checkSelfPermission(context, "com.termux.permission.RUN_COMMAND") == PackageManager.PERMISSION_GRANTED) {
            "尚未授权 Termux 运行命令权限，请在设置中授权后重试"
        }
        val startupData: Map<String, Any> = mapOf("url" to "http://127.0.0.1:${server.listeningPort}", "token" to capability,
            "model" to config.modelName, "vendor" to ProviderCatalog.detect(config.baseUrl).name,
            "taskId" to request.id, "runId" to controllerRunId,
            "conversationId" to request.conversationId.orEmpty(), "chatOnly" to request.chatOnly,
            "profileId" to MessageDigest.getInstance("SHA-256").digest((config.baseUrl + "\u0000" + config.modelName).toByteArray()).joinToString("") { "%02x".format(it) },
            "freshSession" to freshSession,
            "assets" to ASSETS.map { name -> mapOf("name" to name, "sha256" to MessageDigest.getInstance("SHA-256")
                .digest(context.assets.open("phone-cli/$name").use { it.readBytes() }).joinToString("") { "%02x".format(it) }) })
        if (testLauncher != null) { testLauncher.invoke(startupData); return }
        val startup = gson.toJson(startupData)
        val intent = Intent("com.termux.RUN_COMMAND").apply {
            component = ComponentName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/proot-distro")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("login", "ubuntu", "--bind",
                "/data/data/com.termux/files/home/apkclaw-bootstrap:/mnt/apkclaw-bootstrap", "--", "/usr/local/bin/node",
                "-e", BOOTSTRAP))
            putExtra("com.termux.RUN_COMMAND_STDIN", startup + "\n")
            putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        }
        check(context.startService(intent) != null) { "Termux 未能启动 Claude Code；请检查手机运行环境" }
    }

    private inner class Bridge : NanoHTTPD("127.0.0.1", 0) {
        override fun serve(session: IHTTPSession): Response {
            val supplied = session.headers["authorization"].orEmpty().removePrefix("Bearer ")
            val runId = synchronized(stateLock) {
                if (!MessageDigest.isEqual(capability.toByteArray(), supplied.toByteArray())) null else controllerRunId
            } ?: return json(Response.Status.UNAUTHORIZED, mapOf("error" to "unauthorized"))
            if (cancelled.get()) return json(Response.Status.GONE, mapOf("error" to "session stopped"))
            return try {
                when {
                    session.uri == "/control/context" -> {
                        TaskRepository.get().plannerConnected(request.id, runId)
                        json(Response.Status.OK, mapOf("observation" to observation, "taskId" to request.id))
                    }
                    session.uri == "/control/status" -> json(Response.Status.OK, mapOf("active" to true, "closing" to finishing.get()))
                    session.uri == "/control/schema" -> json(Response.Status.OK, mapOf("tools" to toolDefinitions()))
                    session.uri.startsWith("/control/asset/") && session.uri.removePrefix("/control/asset/") in ASSETS ->
                        newFixedLengthResponse(Response.Status.OK, "text/javascript; charset=UTF-8", ClawApplication.instance.assets.open("phone-cli/" + session.uri.removePrefix("/control/asset/")).bufferedReader().use { it.readText() })
                    session.uri == "/control/call" && session.method == Method.POST -> handleTool(session, runId)
                    session.uri == "/control/complete" && session.method == Method.POST -> {
                        val result = gson.fromJson(body(session), JsonObject::class.java)
                        if (request.chatOnly) runCatching { TaskRepository.get().event(request.id, "conversation_session", gson.toJson(mapOf(
                            "sessionId" to result.get("sessionId")?.takeUnless { it.isJsonNull }?.asString,
                            "resumedFrom" to result.get("resumedFrom")?.takeUnless { it.isJsonNull }?.asString))) }
                        synchronized(stateLock) { if (runId == controllerRunId) {
                        controllerExited.countDown()
                        if (!finishing.get()) {
                            val summary = result.get("summary")?.asString.orEmpty().take(3000).replace(config.apiKey, "[credential]")
                            commands.offer(Envelope(runId, if (result.get("failed")?.asBoolean == true) Failure(summary) else Completed(summary)))
                        }
                        } }
                        json(Response.Status.OK, mapOf("accepted" to true))
                    }
                    session.uri in setOf("/v1/messages", "/v1/messages/count_tokens", "/v1/models") -> proxy(session, runId)
                    session.uri == "/api/hello" -> json(Response.Status.OK, emptyMap<String, String>())
                    else -> json(Response.Status.NOT_FOUND, mapOf("error" to "not found"))
                }
            } catch (e: Exception) {
                json(Response.Status.INTERNAL_ERROR, mapOf("error" to e.javaClass.simpleName))
            }
        }

        private fun handleTool(session: IHTTPSession, runId: String): Response {
            if (finishing.get() || controllerExited.count == 0L) return json(Response.Status.GONE, mapOf("error" to "Task finished; no more actions"))
            val value = gson.fromJson(body(session), JsonObject::class.java)
            val name = value.get("name")?.asString.orEmpty()
            if (!toolAllowed(name)) return json(Response.Status.FORBIDDEN, mapOf("error" to "Tool unavailable"))
            val parameters: Map<String, Any> = gson.fromJson(value.getAsJsonObject("arguments") ?: JsonObject(), object : TypeToken<Map<String, Any>>() {}.type)
            val command = Command(name, parameters)
            synchronized(stateLock) {
                if (runId != controllerRunId || cancelled.get()) return json(Response.Status.GONE, mapOf("error" to "Planner revoked; action not executed"))
                if (!pending.compareAndSet(null, command)) return json(Response.Status.CONFLICT, mapOf("error" to "One tool at a time; parallel action was not executed"))
                commands.put(Envelope(runId, command))
            }
            return try { json(Response.Status.OK, command.result.get(120, TimeUnit.SECONDS)) }
            catch (e: Exception) { commands.offer(Envelope(runId, Failure("CLI 工具结果未完成，任务停止；不重放动作"))); throw e }
        }

        private fun body(session: IHTTPSession): String {
            require((session.headers["content-length"]?.toLongOrNull() ?: 0) <= 32 * 1024 * 1024) { "Request too large" }
            // NanoHTTPD otherwise defaults JSON without a charset to ASCII.
            if (session.headers["content-type"].orEmpty().startsWith("application/json")) {
                session.headers["content-type"] = "application/json; charset=UTF-8"
            }
            val files = mutableMapOf<String, String>(); session.parseBody(files)
            return files["postData"].orEmpty()
        }

        private fun proxy(session: IHTTPSession, runId: String): Response {
            val base = config.baseUrl.trimEnd('/').removeSuffix("/v1")
            require(ProviderCatalog.origin(base) != null) { "Model endpoint must be HTTPS" }
            val builder = Request.Builder().url(base + session.uri)
                .header("x-api-key", config.apiKey).header("Authorization", "Bearer ${config.apiKey}")
                .header("anthropic-version", session.headers["anthropic-version"] ?: "2023-06-01")
            // Preserve the real CLI's identity through the bridge; never impersonate a
            // different client when using an official coding-provider endpoint.
            session.headers["user-agent"]?.let { builder.header("User-Agent", it) }
            session.headers["anthropic-beta"]?.let { builder.header("anthropic-beta", it) }
            if (session.method == Method.POST) {
                val value = gson.fromJson(body(session), JsonObject::class.java)
                if (session.uri == "/v1/messages") {
                    value.addProperty("max_tokens", (value.get("max_tokens")?.asInt ?: 8192).coerceIn(1, 8192))
                    val budget = value.getAsJsonObject("thinking")?.get("budget_tokens")?.asInt
                    if (budget != null && budget >= value.get("max_tokens").asInt) {
                        value.getAsJsonObject("thinking").addProperty("budget_tokens", value.get("max_tokens").asInt - 1)
                    }
                    val serialized = gson.toJson(value)
                    java.io.File(ClawApplication.instance.filesDir, "phone-cli-request-metadata.json").writeText(gson.toJson(mapOf(
                        "model" to value.get("model")?.asString, "maxTokens" to value.get("max_tokens")?.asInt,
                        "characters" to serialized.length, "replacementCharacters" to serialized.count { it == '\uFFFD' },
                        "messages" to value.getAsJsonArray("messages")?.size())))
                }
                builder.post(gson.toJson(value).toRequestBody("application/json; charset=UTF-8".toMediaType()))
            }
            else builder.get()
            val call = client.newCall(builder.build()); calls.add(call)
            val response = try { call.execute() } catch (e: Exception) {
                calls.remove(call)
                if (!cancelled.get()) TaskRepository.get().event(request.id, "model_transport_error", e.javaClass.simpleName)
                throw e
            }
            if (!response.isSuccessful) {
                val errorBody = response.body?.string().orEmpty().take(16000)
                val code = response.code
                response.close(); calls.remove(call)
                val fatal = ModelFailure.terminalMessage(code, errorBody)
                TaskRepository.get().event(request.id, if (fatal == null) "model_retryable_error" else "model_blocked", fatal ?: "HTTP $code")
                if (fatal != null) commands.offer(Envelope(runId, Failure(fatal)))
                val status = object : Response.IStatus {
                    override fun getRequestStatus() = code
                    override fun getDescription() = "$code Model response"
                }
                return newFixedLengthResponse(status, "application/json; charset=UTF-8", errorBody)
            }
            val input = response.body?.byteStream() ?: run { response.close(); calls.remove(call); error("Empty model response") }
            val stream = object : FilterInputStream(input) {
                override fun close() { try { super.close() } finally { response.close(); calls.remove(call) } }
            }
            val status = object : Response.IStatus {
                override fun getRequestStatus() = response.code
                override fun getDescription() = "${response.code} Model response"
            }
            return newChunkedResponse(status, response.header("Content-Type") ?: "application/json", stream)
        }

        private fun json(status: Response.Status, value: Any) = newFixedLengthResponse(status, "application/json; charset=UTF-8", gson.toJson(value))
    }

    private fun toolAllowed(name: String) = name in ALLOWED_TOOLS && (!request.chatOnly || name == "finish") && (toolAllowList == null || name in toolAllowList)
    private fun toolDefinitions(): List<Map<String, Any>> = ToolRegistry.getAllTools().filter { toolAllowed(it.getName()) }.map { tool ->
        val parameters = tool.getParametersWithWaitAfter()
        mapOf("name" to tool.getName(), "description" to tool.getDescription(), "inputSchema" to mapOf(
            "type" to "object", "properties" to parameters.associate { it.name to mapOf("type" to it.type, "description" to it.description) },
            "required" to parameters.filter { it.isRequired }.map { it.name }))
    }

    override fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        commands.offer(Envelope(controllerRunId, Failure("Claude Code 已停止")))
        pending.getAndSet(null)?.result?.completeExceptionally(IllegalStateException("Task cancelled"))
        calls.forEach { it.cancel() }; server.stop()
    }
    override fun close() { cancel(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }

    companion object {
        private fun newCapability() = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        private val ASSETS = setOf("phone-controller.mjs", "phone-mcp.mjs", "phone-http.mjs", "phone-outcome.mjs", "phone-models.mjs")
        private const val BOOTSTRAP = """
const fs = require('node:fs'), crypto = require('node:crypto'), url = require('node:url');
const config = JSON.parse(fs.readFileSync(0, 'utf8'));
(async () => {
 const bundle = crypto.createHash('sha256').update(JSON.stringify(config.assets)).digest('hex');
 const dir = '/root/apkclaw-phone/runtime/' + bundle; fs.mkdirSync(dir, {recursive:true,mode:448});
 for (const item of config.assets) {
  if (!/^phone-[a-z]+\.mjs$/.test(item.name)) throw Error('Invalid asset');
  const response = await fetch(config.url+'/control/asset/'+item.name, {headers:{Authorization:'Bearer '+config.token}});
  if (!response.ok) throw Error('Asset download failed');
  const data = Buffer.from(await response.arrayBuffer());
  if (crypto.createHash('sha256').update(data).digest('hex') !== item.sha256) throw Error('Asset integrity mismatch');
  const temporary=dir+'/'+item.name+'.'+config.runId+'.tmp';
  fs.writeFileSync(temporary,data,{mode:384});fs.renameSync(temporary,dir+'/'+item.name);
 }
 globalThis.phoneBridgeStartup=config;
 await import(url.pathToFileURL(dir+'/phone-controller.mjs').href);
})().catch(()=>{console.error('Phone CLI bootstrap failed');process.exitCode=1;});
"""
        private val ALLOWED_TOOLS = setOf("get_screen_info", "find_node_info", "get_installed_apps", "take_screenshot", "wait", "finish",
            "get_task_history", "remember_task_fact", "tap", "long_press", "swipe", "scroll_to_find", "system_key", "input_text", "open_app")
    }
}
