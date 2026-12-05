package com.apk.claw.android.agent.runtime

import android.os.SystemClock
import android.util.Base64
import com.apk.claw.android.ClawApplication
import com.apk.claw.android.agent.AgentCallback
import com.apk.claw.android.agent.AgentConfig
import com.apk.claw.android.agent.guard.*
import com.apk.claw.android.service.ClawAccessibilityService
import com.apk.claw.android.tool.ToolRegistry
import com.apk.claw.android.tool.ToolResult
import com.apk.claw.android.tool.impl.GetScreenInfoTool
import com.apk.claw.android.service.AccessibilityHealth
import com.google.gson.Gson
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Observe -> one decision -> validate -> execute -> verify -> journal. */
class TaskRuntime(private val request: TaskRequest, private val config: AgentConfig,
    private val cancelled: AtomicBoolean, private val gateway: DecisionGateway) {
    fun run(callback: AgentCallback) {
        val repository = TaskRepository.get()
        repository.begin(request)
        var round = repository.lastRound(request.id)
        val initialRound = round
        var tokens = 0
        var terminal = false
        var deadline = Long.MAX_VALUE
        fun finish(status: String, message: String) {
            terminal = true
            repository.finish(request.id, status, round, tokens, message)
            gateway.finished(status, message)
            if (status in setOf("blocked", "failed")) callback.onError(round, IllegalStateException(message), tokens)
            else callback.onComplete(round, message, tokens)
        }
        try {
            val directory = File(ClawApplication.instance.filesDir, "openclaw-memory")
            val preferencesFile = File(directory, "user-preferences.txt")
            val preferences = if (preferencesFile.isFile) preferencesFile.readText().take(8000) else ""
            val policy = BrowsingPolicy(directory, preferences, "")
            val ledger = ContentVisitLedger(directory, request.id)
            val guard = ProgressGuard()
            val receipts = ArrayDeque(repository.recentReceipts(request.id))
            val browsing = request.browsing || TaskIntent.taskType(request.goal) == TaskType.BROWSING
            val deduplicate = browsing && !Regex("重新查看|复查|核对|指定笔记").containsMatchIn(request.goal)
            deadline = if (request.stopMode == StopMode.UNTIL_TIME)
                SystemClock.elapsedRealtime() + (request.deadlineAt - System.currentTimeMillis()) else Long.MAX_VALUE
            var currentPost = ""
            var restriction: String? = null
            var lastFingerprint = ""
            var lastChangeAt = SystemClock.elapsedRealtime()
            var image: String? = null
            var imageFingerprint = ""
            var noToolResponses = 0
            var lastToolObservation = ""
            var previousTool: ExecutedToolReceipt? = null
            val gson = Gson()
            while (!cancelled.get() && (request.continuous || round - initialRound < config.maxIterations) && SystemClock.elapsedRealtime() < deadline) {
                round++
                callback.onLoopStart(round)
                if (cancelled.get()) break
                if (!ClawAccessibilityService.isRunning()) {
                    val waitingAt = SystemClock.elapsedRealtime()
                    repository.event(request.id, "accessibility_wait", "等待系统恢复无障碍连接；期间不执行动作")
                    when (ConnectionWait.await(ClawAccessibilityService::isRunning,
                        { AccessibilityHealth.enabled(ClawApplication.instance) }, { cancelled.get() },
                        SystemClock::elapsedRealtime, Thread::sleep, deadline)) {
                        ConnectionWait.Result.READY -> {
                            image = null; imageFingerprint = ""
                            lastChangeAt += SystemClock.elapsedRealtime() - waitingAt
                            repository.event(request.id, "accessibility_reconnected", "已恢复连接，重新读屏")
                        }
                        ConnectionWait.Result.CANCELLED, ConnectionWait.Result.DEADLINE -> break
                        ConnectionWait.Result.DISABLED -> error("无障碍授权已关闭，请在系统设置中开启；没有执行下一步。")
                        ConnectionWait.Result.TIMEOUT -> error("无障碍仍已授权，但系统连接45秒未恢复；请检查后台省电策略或使用电脑修复连接。")
                    }
                }
                val service = ClawAccessibilityService.getInstance() ?: continue
                val screen = service.getScreenTree()
                if (screen == null) {
                    repository.finish(request.id, "blocked", round, tokens, "Protected screen")
                    terminal = true; callback.onSystemDialogBlocked(round, tokens); return
                }
                val before = ProgressGuard.fingerprint(screen)
                if (screen.contains("[password]")) error("当前界面包含凭证输入框，自动操作已停止；请手动处理后发送新指令")
                if (before != lastFingerprint) { lastFingerprint = before; lastChangeAt = SystemClock.elapsedRealtime() }
                if (SystemClock.elapsedRealtime() - lastChangeAt > 180_000) error("页面三分钟没有可验证进展，已停止；不会自动重跑旧目标")
                val identity = ContentIdentity.parse(screen)
                if (browsing && identity != null) {
                    if (identity.key() != currentPost) {
                        currentPost = identity.key()
                        restriction = if (policy.noProducts && Regex("冰箱|空调|洗衣机|马桶|净水器|油烟机|沙发|电视|选购|测评|开箱").containsMatchIn(identity.title))
                            "用户要求不看单品；返回推荐页选择其他内容。"
                        else if (deduplicate) ledger.enter(identity, System.currentTimeMillis()) else null
                        val contentAge = (System.currentTimeMillis() - ledger.contentSince(currentPost, System.currentTimeMillis())).coerceAtLeast(0)
                        guard.enterContent(currentPost, SystemClock.elapsedRealtime() - contentAge)
                    }
                } else if (!screen.contains("com.xingin.xhs") || isFeed(screen)) {
                    currentPost = ""; restriction = null; ledger.leaveContent(); guard.enterContent("", SystemClock.elapsedRealtime())
                } else if (browsing && currentPost.isEmpty()) {
                    guard.enterContent("unidentified-xhs-detail", SystemClock.elapsedRealtime())
                }
                val planningStarted = SystemClock.elapsedRealtime()
                val decision = gateway.decide(Observation(request.goal, screen, policy.context() + "\n用户后续明确偏好（新要求优先）：\n" + repository.guidanceContext(), ledger.context(), receipts.toList(), restriction,
                    image.takeIf { imageFingerprint == before }, if (deadline == Long.MAX_VALUE) 100_000 else deadline - SystemClock.elapsedRealtime(), repository.taskFacts(request.id), lastToolObservation, previousTool,
                    request.stoppingRule(System.currentTimeMillis()), request.stopMode, request.deadlineAt))
                // Network/compaction time is not evidence that phone gestures made no progress.
                lastChangeAt += SystemClock.elapsedRealtime() - planningStarted
                image = null
                tokens += decision.tokens
                if (cancelled.get()) break
                if (SystemClock.elapsedRealtime() >= deadline) break
                if (decision.message.isNotBlank()) callback.onContent(round, decision.message.take(1200))
                val name = decision.tool
                if (name == null) {
                    if (!request.continuous && Regex("反思|解释|分析|别操作|不要操作|啥也别做|历史|以前|记忆|做过什么").containsMatchIn(request.goal)) {
                        finish("completed", decision.message); return
                    }
                    noToolResponses++
                    receipts.addLast("模型未提供动作，没有操作设备；需要一个工具或 finish 明确结束。")
                    if (noToolResponses >= 2) error("模型没有提供可执行动作，任务停止；未假定目标完成")
                    continue
                }
                noToolResponses = 0
                val parameters = if (decision.tool == "open_app") decision.parameters.toMutableMap().apply {
                    val pkg = get("package_name")?.toString().orEmpty()
                    AppInstancePolicy.explicitChoice(request.goal, pkg)?.let { put("instance", it) }
                } else decision.parameters
                val displayName = ToolRegistry.getDisplayName(name)
                callback.onToolCall(round, name, displayName, gson.toJson(parameters))
                val mutation = name !in OBSERVERS
                val recovery = name == "system_key" && parameters["key"] in listOf("back", "home")
                val independentNavigation = name == "open_app" || recovery
                val fresh = service.getScreenTree()
                val connectionChanged = ClawAccessibilityService.getInstance() !== service || !ClawAccessibilityService.isRunning()
                var rejection: String? = when {
                    connectionChanged -> "无障碍连接已经变化，本轮动作未执行；等待连接后重新读屏规划。"
                    mutation && !independentNavigation && !ActionPrecondition.matches(name, parameters, screen, fresh.orEmpty()) -> "动作目标已变化，动作未执行；根据新屏幕重新规划。"
                    mutation && restriction != null && !recovery -> guard.deny(restriction)
                    browsing && policy.noSearch && name == "input_text" && screen.contains("搜索") -> guard.deny("禁止搜索；返回推荐页。")
                    browsing && name == "input_text" && screen.contains("com.xingin.xhs") && currentPost.isEmpty() -> guard.deny("无法确认当前作者和笔记，不能绑定互动去重记录；请返回推荐页重新选择。")
                    else -> null
                }
                val blockedFinish = name == "finish" && parameters["status"] == "blocked"
                if (name == "finish" && request.shouldContinue(System.currentTimeMillis()) && !blockedFinish) {
                    rejection = "阶段进度已记录，整个任务仍在运行。${request.stoppingRule(System.currentTimeMillis())}请继续根据当前屏幕执行，不要因达到某个工具次数结束。"
                }
                if (blockedFinish && request.continuous && TaskIntent.isInternalLimitReason(parameters["summary"].toString())) {
                    rejection = "内部次数不是用户任务的结束条件，请继续执行。"
                }
                if (mutation && rejection == null) {
                    rejection = guard.beforeAction(fresh, SystemClock.elapsedRealtime())
                    if (rejection != null && !connectionChanged && fresh != null && recovery && (request.continuous || !guard.shouldStop())) { guard.recoveryAttempt(); rejection = null }
                }
                if (guard.shouldStop()) {
                    if (!request.continuous) error("反复触发防重复保护，任务已停止。")
                    if (!recovery) rejection = "重复操作路径已封锁；请先用返回或主页离开当前内容，再选择其他内容。"
                }
                if (browsing && name == "input_text" && currentPost.isNotEmpty() && rejection == null &&
                    !ledger.reserveInteraction(currentPost, InteractionIdentity.replyTarget(screen), System.currentTimeMillis())) {
                    rejection = guard.deny("这条评论的回复已有输入尝试，结果按已发送或未知处理；禁止重复输入或补发。请选择其他评论。")
                }
                val sendingComment = browsing && name == "tap" && ActionPrecondition.targetsLabel(screen, parameters, "发送")
                if (sendingComment && rejection == null) {
                    if (currentPost.isEmpty()) rejection = "尚未重新确认当前笔记身份；请先退出编辑框，读取作者和标题后再回复。"
                    else if (!ledger.reserveInteraction(currentPost, "send:" + InteractionIdentity.replyTarget(screen), System.currentTimeMillis()))
                        rejection = "这条回复已有发送尝试，结果可能已发送或未知；禁止再次点击发送。请查看评论列表核实，或换其他评论。"
                }
                if (cancelled.get()) break
                val result = if (rejection != null) ToolResult.error(rejection) else ToolRegistry.executeTool(name, parameters)
                previousTool = ExecutedToolReceipt(name, parameters, (if (result.isSuccess) result.data else result.error).orEmpty().take(16000), !result.isSuccess)
                lastToolObservation = if (name in setOf("get_screen_info", "take_screenshot")) "" else
                    "$name: ${if (result.isSuccess) result.data else result.error}".take(16000)
                if (cancelled.get()) break
                callback.onToolResult(round, name, displayName, gson.toJson(parameters), result)
                val afterScreen = service.getScreenTree().orEmpty()
                val afterFingerprint = ProgressGuard.fingerprint(afterScreen)
                if (recovery && result.isSuccess && afterFingerprint != before) guard.successfulRecovery()
                val detail = if (name == "get_screen_info") "已重新读取实时屏幕" else (if (result.isSuccess) result.data else result.error).orEmpty().take(300)
                repository.receipt(request.id, round, name, before, afterFingerprint, result.isSuccess, detail)
                receipts.addLast("$round $name: ${if (result.isSuccess) "tool_success" else "failed"}; screen_changed=${before != afterFingerprint}; $detail")
                while (receipts.size > 12) receipts.removeFirst()
                if (result.error == GetScreenInfoTool.SYSTEM_DIALOG_BLOCKED) {
                    repository.finish(request.id, "blocked", round, tokens, "Protected screen")
                    terminal = true; callback.onSystemDialogBlocked(round, tokens); return
                }
                if (name == "take_screenshot" && result.isSuccess) {
                    val file = File(result.data.orEmpty()).canonicalFile
                    val allowed = ClawApplication.instance.cacheDir.canonicalPath + File.separator
                    if (file.path.startsWith(allowed) && file.isFile && file.length() <= 4 * 1024 * 1024) {
                        image = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                        imageFingerprint = afterFingerprint
                    }
                }
                if (name == "finish" && result.isSuccess) {
                    gateway.executed(previousTool!!, afterScreen, null)
                    if (blockedFinish) finish("blocked", result.data.orEmpty())
                    else finish("completed", result.data.orEmpty())
                    return
                }
                gateway.executed(previousTool!!, afterScreen, image)
            }
            when {
                cancelled.get() -> finish("cancelled", "任务已停止；旧目标不会自动恢复。")
                SystemClock.elapsedRealtime() >= deadline -> finish("completed", "已达到指定时限，任务停止；浏览记录已保存。")
                else -> finish("blocked", "多次尝试仍未完成当前目标，已停止。请检查最近执行记录。")
            }
        } catch (e: Exception) {
            if (!terminal) {
                if (cancelled.get() || Thread.currentThread().isInterrupted) finish("cancelled", "任务已停止。")
                else if (SystemClock.elapsedRealtime() >= deadline) finish("completed", "已达到指定时限，任务停止。")
                else finish("failed", e.message ?: e.javaClass.simpleName)
            }
        }
    }
    private fun isFeed(screen: String) = (screen.contains("text=\"发现\"") || screen.contains("text=\"推荐\"")) &&
        screen.contains("text=\"我\"") && !screen.contains("desc=\"图片,第")
    companion object {
        private val OBSERVERS = setOf("get_screen_info", "find_node_info", "get_installed_apps", "take_screenshot", "wait", "finish", "send_file", "get_task_history", "remember_task_fact")
    }
}
