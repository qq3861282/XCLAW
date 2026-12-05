package com.apk.claw.android

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.agent.*
import com.apk.claw.android.agent.guard.ProgressGuard
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.channel.Channel
import com.apk.claw.android.channel.ChannelSetup
import com.apk.claw.android.service.ClawAccessibilityService
import com.apk.claw.android.tool.ToolResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Real timed browsing; read-only UI operations only, never a social interaction. */
@RunWith(AndroidJUnit4::class)
class TimedBrowsingPhoneCliInstrumentedTest {
    private fun isAppChoice(parameters: String, clone: Boolean): Boolean {
        val screen = ClawAccessibilityService.getInstance()?.getScreenTree().orEmpty()
        if (!screen.startsWith("Package: com.miui.securitycore\n") || !screen.contains("请选择要使用的应用")) return false
        val args = com.google.gson.Gson().fromJson(parameters, com.google.gson.JsonObject::class.java)
        val x = args.get("x")?.asInt ?: return false; val y = args.get("y")?.asInt ?: return false
        val bounds = Regex("bounds=\\[(-?\\d+),\\s*(-?\\d+)\\]\\[(-?\\d+),\\s*(-?\\d+)\\]")
        val lines = screen.lines()
        val label = if (clone) "双开小红书" else "小红书"
        val icon = lines.firstOrNull { it.contains("desc=\"$label\"") }?.let { bounds.find(it) } ?: return false
        val left = icon.groupValues[1].toInt(); val right = icon.groupValues[3].toInt()
        return lines.filter { it.contains("desc=\"$label\"") || it.contains("text=\"小红书\"") }.any { line ->
            val b = bounds.find(line) ?: return@any false
            val l = b.groupValues[1].toInt(); val t = b.groupValues[2].toInt()
            val r = b.groupValues[3].toInt(); val bottom = b.groupValues[4].toInt()
            (l + r) / 2 in left..right && x in l until r && y in t until bottom
        }
    }
    @Test fun realXiaohongshuBrowsingRunsUntilItsRequestedTime() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        appViewModel.pauseAutomation()
        val messageId = "timed-browsing-test-" + UUID.randomUUID()
        val minutes = InstrumentationRegistry.getArguments().getString("soak_minutes")?.toIntOrNull()?.coerceIn(2,60) ?: 2
        val clone = InstrumentationRegistry.getArguments().getString("soak_instance") == "clone"
        val app = if (clone) "第二个小红书分身（右边）" else "小红书主应用（左边第一个）"
        val iconLabel = if (clone) "双开小红书" else "小红书"
        if(clone) {
            ClawAccessibilityService.getInstance()!!.pressHome();Thread.sleep(500)
            val selection=com.apk.claw.android.tool.impl.OpenAppTool().execute(mapOf("package_name" to "com.xingin.xhs","instance" to "clone"))
            assertTrue("Clone preflight failed: ${selection.error}",selection.isSuccess)
            assertTrue(selection.data.orEmpty().contains("system picker selection verified: clone"))
        }
        val ended = CountDownLatch(1); val completed = AtomicBoolean(false); val swipes = AtomicInteger()
        val errors = CopyOnWriteArrayList<String>(); val screens = mutableSetOf<String>()
        var taskId = ""; var deadline = 0L; var firstSwipeAt = 0L
        val start = System.currentTimeMillis()
        val allowed = setOf("get_screen_info", "get_installed_apps", "take_screenshot", "open_app", "system_key", "swipe", "wait", "finish", "tap", "remember_task_fact", "get_task_history")
        val actor = TaskOrchestrator(
            agentConfigProvider = { appViewModel.getAgentConfig().copy(maxIterations = 1) }, onTaskFinished = {},
            paused = { false }, recordPreferences = {}, sessionStore = InMemoryTaskSessionStore(),
            ui = object : TaskUi {
                override fun started(goal: String, channel: Channel) = Unit
                override fun running(round: Int, channel: Channel) = Unit
                override fun finished(failed: Boolean) = Unit
            }, deliver = { _, _, _ -> },
            agentFactory = {
                val actual = AgentServiceFactory.create()
                object : AgentService by actual {
                    override fun executeTask(request: TaskRequest, callback: AgentCallback) {
                        taskId = request.id; deadline = request.deadlineAt
                        assertEquals(StopMode.UNTIL_TIME, request.stopMode); assertTrue(request.browsing)
                        actual.executeTask(request, object : AgentCallback by callback {
                            override fun onToolCall(round: Int, toolId: String, toolName: String, parameters: String) {
                                if (toolId !in allowed || (toolId == "tap" && !isAppChoice(parameters,clone)) || (toolId == "open_app" && !parameters.contains("com.xingin.xhs")) ||
                                    (toolId == "system_key" && !parameters.contains("back") && !parameters.contains("home"))) {
                                    errors.add("Unexpected action: $toolId"); actual.cancel()
                                }
                                callback.onToolCall(round, toolId, toolName, parameters)
                            }
                            override fun onToolResult(round: Int, toolId: String, toolName: String, parameters: String, result: ToolResult) {
                                if (toolId == "swipe" && result.isSuccess) {
                                    if (firstSwipeAt == 0L) firstSwipeAt = System.currentTimeMillis()
                                    swipes.incrementAndGet()
                                    screens.add(ProgressGuard.fingerprint(ClawAccessibilityService.getInstance()?.getScreenTree()).hashCode().toString())
                                }
                                callback.onToolResult(round, toolId, toolName, parameters, result)
                            }
                            override fun onComplete(round: Int, finalAnswer: String, totalTokens: Int) {
                                completed.set(finalAnswer.contains("指定时限")); callback.onComplete(round, finalAnswer, totalTokens); ended.countDown()
                            }
                            override fun onError(round: Int, error: Exception, totalTokens: Int) {
                                errors.add(error.message.orEmpty()); callback.onError(round, error, totalTokens); ended.countDown()
                            }
                            override fun onSystemDialogBlocked(round: Int, totalTokens: Int) {
                                errors.add("Screen unavailable"); callback.onSystemDialogBlocked(round, totalTokens); ended.countDown()
                            }
                        })
                    }
                }
            })
        try {
            ChannelSetup(actor).inboundListener.onMessageReceived(Channel.WECHAT,
                "刷小红书${minutes}分钟，使用$app，持续滑动推荐流浏览不同内容。允许打开$app、返回、滑动、读屏和等待，以及保存当前任务事实。启动时若出现系统双开选择框，仅可点击content-desc为“$iconLabel”的应用图标。进入小红书后禁止任何点击、输入、点赞、评论、收藏或关注，不打开笔记详情。到指定时间结束。", messageId)
            assertTrue("Timed browsing did not return", ended.await((minutes * 60 + 90).toLong(), TimeUnit.SECONDS))
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putInt("timed_xhs_swipes", swipes.get()); putInt("timed_xhs_distinct_screens", screens.size)
                putLong("timed_xhs_elapsed_seconds", (System.currentTimeMillis() - start) / 1000)
                putLong("timed_xhs_first_swipe_delay_seconds", if (firstSwipeAt == 0L) -1 else (firstSwipeAt - start) / 1000)
                putBoolean("timed_xhs_deadline_completion", completed.get()); putString("timed_xhs_errors", errors.joinToString(";"))
                putBoolean("social_interactions_permitted", false)
                putInt("timed_xhs_planner_sessions",TaskRepository.get().plannerSessionCount(taskId))
                putString("timed_xhs_instance", if(clone) "clone" else "main")
                val db=TaskRepository.get().readableDatabase
                db.rawQuery("SELECT count(*) FROM runtime_events WHERE task_id=? AND kind='planner_restart'", arrayOf(taskId)).use { it.moveToFirst();putInt("timed_xhs_planner_restarts",it.getInt(0)) }
                db.rawQuery("SELECT count(*) FROM task_facts WHERE task_id=?", arrayOf(taskId)).use { it.moveToFirst();putInt("timed_xhs_saved_facts",it.getInt(0)) }
                db.rawQuery("SELECT created_at FROM receipts WHERE task_id=? ORDER BY id", arrayOf(taskId)).use {
                    var previous=0L;var maxGap=0L
                    while(it.moveToNext()){ val at=it.getLong(0);if(previous>0) maxGap=maxOf(maxGap,at-previous);previous=at }
                    putLong("timed_xhs_max_action_gap_seconds",maxGap/1000)
                }
            })
            assertTrue("Timed browsing failed: $errors", errors.isEmpty()); assertTrue(completed.get())
            assertTrue(System.currentTimeMillis() >= deadline)
            assertTrue("No sustained browsing occurred", swipes.get() >= 3 && screens.size >= 2)
            assertTrue("The task spent most of its duration waiting to start", firstSwipeAt > 0 && firstSwipeAt - start < 60_000)
            if (minutes >= 10) assertTrue("Planner rotation was not exercised",TaskRepository.get().plannerSessionCount(taskId) >= 2)
        } finally {
            actor.shutdown()
            val db = TaskRepository.get().writableDatabase
            for (table in listOf("receipts", "task_facts", "planner_sessions", "runtime_events")) db.delete(table, "task_id=?", arrayOf(taskId))
            db.delete("tasks", "id=?", arrayOf(taskId))
            db.delete("inbound_messages", "message_key=?", arrayOf("WECHAT:$messageId"))
        }
    }
}
