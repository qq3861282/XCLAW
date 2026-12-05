package com.apk.claw.android

import com.apk.claw.android.agent.*
import com.apk.claw.android.agent.guard.BrowsingPolicy
import com.apk.claw.android.agent.guard.AppInstancePolicy
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.channel.Channel
import com.apk.claw.android.channel.ChannelManager
import com.apk.claw.android.service.ClawAccessibilityService
import com.apk.claw.android.tool.ToolResult
import com.apk.claw.android.utils.KVUtils
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import com.apk.claw.android.channel.feishu.FeishuRoutes
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.CountDownLatch

/** A logical task survives planner sessions and follow-ups; one worker owns the phone. */
class TaskOrchestrator(
    private val agentConfigProvider: () -> AgentConfig,
    private val onTaskFinished: () -> Unit,
    private val agentFactory: () -> AgentService = { AgentServiceFactory.create() },
    private val paused: () -> Boolean = { KVUtils.isAutomationPaused() },
    private val accessibilityReady: () -> Boolean = { ClawAccessibilityService.isRunning() },
    private val acceptMessage: (String) -> Boolean = { TaskRepository.get().acceptMessage(it) },
    private val sessionStore: TaskSessionStore = PersistentTaskSessionStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val recordPreferences: (String) -> Unit = { prompt ->
        val directory = File(ClawApplication.instance.filesDir, "openclaw-memory")
        val source = File(directory, "user-preferences.txt")
        BrowsingPolicy(directory, if (source.isFile) source.readText() else "", prompt)
        AppInstancePolicy.record(directory, prompt)
        TaskRepository.get().recordGuidance(prompt)
    },
    private val ui: TaskUi = FloatingTaskUi,
    private val deliver: (Channel, String, String) -> Unit = { channel, message, id ->
        ChannelManager.sendMessage(channel, message, id); ChannelManager.flushMessages(channel)
    },
    private val deliverFinal: (Channel, String, String, String) -> Unit = { channel, text, route, _ -> deliver(channel, text, route) },
    private val conversationReply: ((AgentConfig, String, String, String) -> ConversationReply)? = null
) {
    private val lock = Any()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private val conversationWorker = Executors.newSingleThreadExecutor()
    private val conversationStopEpoch = AtomicLong()
    private val conversationPlannerState = lazy { ConversationPlanner(ConversationMemoryStore(
        File(ClawApplication.instance.filesDir, "conversations"))) }
    private val conversationPlanner get() = conversationPlannerState.value
    private var agent: AgentService? = null
    private data class Pending(val channel: Channel, val messageId: String, val request: TaskRequest)
    private var pending: Pending? = null
    private var generation = 0L
    private var session: TaskSession? = null
    private var sessionLoaded = false
    @Volatile private var round = 0
    @Volatile private var lastTool = "尚未执行动作"
    @Volatile private var lastProgressAt = 0L
    @Volatile private var lastActionAt = 0L
    @Volatile var inProgressTaskMessageId: String = ""
        private set
    @Volatile var inProgressTaskChannel: Channel? = null
        private set

    private fun loadSession(): TaskSession? = synchronized(lock) {
        if (!sessionLoaded) { session = sessionStore.load(); sessionLoaded = true }
        session
    }
    private fun saveSession(value: TaskSession) = synchronized(lock) {
        sessionStore.save(value); session = value; sessionLoaded = true
    }
    fun initAgent() = synchronized(lock) {
        val config = agentConfigProvider()
        if (agent == null) agent = agentFactory().also { it.initialize(config) }
        else agent!!.updateConfig(config)
    }
    fun updateAgentConfig(): Boolean = try { initAgent(); true } catch (_: Exception) { false }
    fun isTaskRunning(): Boolean = synchronized(lock) { pending != null || inProgressTaskMessageId.isNotEmpty() || agent?.isRunning() == true }
    fun tryAcquireTask(messageId: String, channel: Channel): Boolean = synchronized(lock) {
        if (paused() || isTaskRunning()) false
        else { inProgressTaskMessageId = messageId; inProgressTaskChannel = channel; true }
    }
    fun startNewTask(channel: Channel, task: String, messageID: String) = submit(channel, task, messageID)
    fun submit(channel: Channel, text: String, messageId: String) {
        scheduler.execute { processIncoming(channel, text, messageId) }
    }
    private fun processIncoming(channel: Channel, text: String, messageId: String) {
        try {
            if (!acceptMessage("${channel.name}:$messageId")) return
            val prompt = text.trim()
            val scope = if (channel == Channel.FEISHU) FeishuRoutes.parse(messageId)?.conversation else null
            val existing = loadSession()
            val ownsConversation = scope == null || existing == null || existing.request.conversationId == scope
            if (TaskIntent.isStop(prompt)) {
                if (!ownsConversation && existing?.active == true) {
                    conversationStopEpoch.incrementAndGet()
                    if (conversationPlannerState.isInitialized()) conversationPlanner.cancel()
                    send(channel, "当前对话没有可停止的手机任务；待处理的对话请求已撤销。", messageId); return
                }
                val taskId = loadSession()?.request?.id ?: messageId
                cancelCurrentTask(); deliverFinal(channel, "已停止，收到新指令前不会继续。", messageId, "$taskId:stop:$messageId"); return
            }
            if (TaskIntent.isStatus(prompt)) { send(channel, if (ownsConversation) status() else "当前对话没有手机任务。", messageId); return }
            val config = agentConfigProvider()
            if (scope != null && config.runtimeBackend == "PHONE_CLI") {
                val epoch = conversationStopEpoch.get()
                conversationWorker.execute {
                    if (epoch != conversationStopEpoch.get()) return@execute
                    try {
                        val current = loadSession()?.takeIf { it.request.conversationId == scope }
                        val context = current?.let { "任务=${it.request.goal}; 运行=${it.active}; 结果=${it.outcome}; ${it.request.userStoppingRule(clock())}" } ?: "没有本对话的手机任务。"
                        val reply = conversationReply?.invoke(config, scope, prompt, context)
                            ?: conversationPlanner.reply(config, scope, prompt, context)
                        val applied = CountDownLatch(1)
                        scheduler.execute applyReply@ {
                          try {
                            if (epoch != conversationStopEpoch.get()) return@applyReply
                            when (reply.kind) {
                                "ANSWER" -> send(channel, reply.answer, messageId)
                                "TASK" -> processRequest(channel, reply.task, messageId, scope, false)
                                "UPDATE" -> {
                                    val latest = loadSession()
                                    if (current == null || latest?.request?.id != current.request.id) send(channel, "当前任务已经变化，请重新说明要修改的任务。", messageId)
                                    else processRequest(channel, prompt, messageId, scope, true)
                                }
                                else -> send(channel, "对话返回格式无效，没有执行操作。", messageId)
                            }
                          } finally { applied.countDown() }
                        }
                        check(applied.await(20, TimeUnit.SECONDS)) { "对话结果尚未提交，请查询状态。" }
                    } catch (e: Exception) {
                        if (epoch == conversationStopEpoch.get()) scheduler.execute {
                            send(channel, "对话暂时失败，当前手机任务未因此取消：${e.message?.take(600)}", messageId)
                        }
                    }
                }
                return
            }
            processRequest(channel, prompt, messageId, "", false)
        } catch (e: Exception) { send(channel, "任务未能启动：${e.message}", messageId) }
    }
    private fun processRequest(channel: Channel, prompt: String, messageId: String, scope: String, forceUpdate: Boolean) {
        try {
            val current = loadSession()
            if (scope.isNotEmpty() && current?.active == true && current.request.conversationId != scope) {
                send(channel, "手机已有其他对话的任务，请等待该任务结束后再启动。", messageId); return
            }
            val previous = loadSession()?.takeIf { scope.isEmpty() || it.request.conversationId == scope }
            val request = TaskIntent.resolve(prompt, previous?.request, clock(), forceUpdate)?.copy(conversationId = scope)
            if (request == null) { send(channel, "当前没有可继续的任务，请告诉我想做什么。", messageId); return }
            val continuing = request.id == previous?.request?.id
            val requestGeneration = synchronized(lock) {
                generation++; pending = null; agent?.cancel()
                inProgressTaskMessageId = ""; inProgressTaskChannel = null
                generation
            }
            recordPreferences(request.goal)
            synchronized(lock) {
                if (generation != requestGeneration) return
                saveSession(TaskSession(request, channel.name, messageId, !paused(), pendingStart = true))
            }
            if (paused()) { send(channel, "要求已保存；自动任务已暂停，请在手机首页开始接收任务。", messageId); return }
            if (!accessibilityReady()) {
                send(channel, "任务已保存，等待无障碍服务连接后继续；请先开启无障碍服务。", messageId); return
            }
            synchronized(lock) {
                if (generation != requestGeneration) return
                pending = Pending(channel, messageId, request)
            }
            send(channel, (if (continuing) "已更新要求，继续原任务。" else "已收到任务。") + request.userStoppingRule(clock()), messageId)
            scheduler.execute(::pump)
        } catch (e: Exception) { send(channel, "任务未能启动：${e.message}", messageId) }
    }
    private fun status(): String = synchronized(lock) {
        val state = session
        if (state?.pendingStart == true && !isTaskRunning()) return "要求已保存，等待开启接收任务或无障碍服务。"
        if (!isTaskRunning()) return state?.outcome?.takeIf { it.isNotBlank() }?.let { "当前未运行。上次结果：$it" } ?: "当前没有运行任务。"
        val request = state?.request ?: return "正在准备任务。"
        val elapsed = ((clock() - request.startedAt).coerceAtLeast(0) / 60_000)
        val waiting = if (clock() - lastActionAt > 45_000) "正在等待模型规划或网络恢复，尚未执行下一步。" else ""
        "任务已开始${elapsed}分钟，最近动作：$lastTool。$waiting${request.userStoppingRule(clock())}"
    }
    /** Restore only explicitly active continuous tasks; archived goals are never auto-run. */
    fun recoverIfNeeded() {
        scheduler.execute {
            try {
                if (paused() || !accessibilityReady() || isTaskRunning()) return@execute
                val saved = loadSession() ?: return@execute
                if ((!saved.pendingStart && (!saved.active || !saved.request.continuous)) || saved.messageId.isBlank()) return@execute
                val channel = Channel.valueOf(saved.channel)
                if (saved.request.stopMode == StopMode.UNTIL_TIME && !saved.request.shouldContinue(clock())) {
                    val message = "已到指定结束时间，任务已停止。"
                    saveSession(saved.copy(active = false, outcome = message))
                    deliverFinal(channel, message, saved.messageId, saved.request.id); return@execute
                }
                synchronized(lock) { generation++; pending = Pending(channel, saved.messageId, saved.request) }
                send(channel, "正在从保存的任务状态恢复，将先重新读屏。${saved.request.userStoppingRule(clock())}", saved.messageId)
                pump()
            } catch (_: Exception) { /* Saved state remains available for a later connection or explicit instruction. */ }
        }
    }
    fun cancelCurrentTask() {
        conversationStopEpoch.incrementAndGet()
        if (conversationPlannerState.isInitialized()) conversationPlanner.cancel()
        synchronized(lock) {
            generation++; pending = null; agent?.cancel()
            inProgressTaskMessageId = ""; inProgressTaskChannel = null
            loadSession()?.let { saveSession(it.copy(active = false, outcome = "用户已停止任务。", pendingStart = false)) }
        }
        ui.finished(true); onTaskFinished()
    }
    private fun pump() {
        val work: Pending
        val token: Long
        synchronized(lock) {
            if (pending == null || paused()) return
            if (agent?.isRunning() == true) { scheduler.schedule(::pump, 100, TimeUnit.MILLISECONDS); return }
            if (inProgressTaskMessageId.isNotEmpty()) return
            work = pending!!; pending = null; token = ++generation
            loadSession()?.takeIf { it.request.id == work.request.id }?.let { saveSession(it.copy(active = true, pendingStart = false)) }
            inProgressTaskMessageId = work.messageId; inProgressTaskChannel = work.channel
            round = 0; lastTool = "正在观察当前屏幕"; lastProgressAt = clock(); lastActionAt = clock()
        }
        fun owns() = synchronized(lock) { token == generation }
        fun terminal(message: String, failed: Boolean) {
            synchronized(lock) {
                if (token != generation) return
                saveSession(TaskSession(work.request, work.channel.name, work.messageId, false, message))
                inProgressTaskMessageId = ""; inProgressTaskChannel = null
            }
            // A notification error must never turn a completed task into a failed/replayed task.
            runCatching { deliverFinal(work.channel, message, work.messageId, work.request.id) }
            ui.finished(failed); onTaskFinished()
            scheduler.schedule(::pump, 100, TimeUnit.MILLISECONDS)
        }
        try {
            synchronized(lock) {
                if (token != generation) return
                if (agent == null) initAgent()
                ui.started(work.request.goal, work.channel)
                agent!!.executeTask(work.request, object : AgentCallback {
                    override fun onLoopStart(round: Int) {
                        if (!owns()) return
                        this@TaskOrchestrator.round = round; ui.running(round, work.channel)
                    }
                    override fun onContent(round: Int, content: String) = Unit
                    override fun onToolCall(round: Int, toolId: String, toolName: String, parameters: String) {
                        if (owns()) lastTool = toolName
                    }
                    override fun onToolResult(round: Int, toolId: String, toolName: String, parameters: String, result: ToolResult) {
                        if (owns()) lastActionAt = clock()
                    }
                    override fun onComplete(round: Int, finalAnswer: String, totalTokens: Int) = terminal(finalAnswer, false)
                    override fun onError(round: Int, error: Exception, totalTokens: Int) = terminal("任务遇到阻塞，已停止：${error.message}", true)
                    override fun onSystemDialogBlocked(round: Int, totalTokens: Int) = terminal("系统界面暂时无法读取，已停止。请处理手机弹窗后继续。", true)
                })
            }
        } catch (e: Exception) { terminal("任务未启动：${e.message}", true) }
    }
    private fun send(channel: Channel, message: String, messageId: String) { deliver(channel, message, messageId) }
    fun shutdown() { cancelCurrentTask(); agent?.shutdown(); conversationWorker.shutdownNow(); scheduler.shutdownNow() }
}
