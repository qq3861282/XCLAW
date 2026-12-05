package com.apk.claw.android

import android.content.Intent
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.agent.*
import com.apk.claw.android.agent.runtime.TaskRepository
import com.apk.claw.android.agent.runtime.TaskRequest
import com.apk.claw.android.agent.runtime.TaskUi
import com.apk.claw.android.channel.Channel
import com.apk.claw.android.channel.ChannelSetup
import com.apk.claw.android.service.ClawAccessibilityService
import com.apk.claw.android.tool.ToolResult
import com.apk.claw.android.ui.home.HomeActivity
import com.apk.claw.android.utils.KVUtils
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Inject the exact channel callback; do not send a WeChat message or change account settings. */
@RunWith(AndroidJUnit4::class)
class ChannelToClaudeInstrumentedTest {
    @Test fun aChannelMessageReachesRealClaudeAndTheApkOpensDouyin() {
        assertEquals("PHONE_CLI", KVUtils.getRuntimeBackend())
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        appViewModel.pauseAutomation()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Keep the APK in the background, as it is during normal channel-driven use.
        ClawAccessibilityService.getInstance()!!.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        val backgroundDeadline = android.os.SystemClock.elapsedRealtime() + 3000
        while (android.os.SystemClock.elapsedRealtime() < backgroundDeadline) {
            val current = ClawAccessibilityService.getInstance()?.getScreenTree()?.lineSequence()?.firstOrNull().orEmpty()
            if (current.startsWith("Package: ") && current != "Package: ${context.packageName}" && current != "Package: com.ss.android.ugc.aweme") break
            Thread.sleep(100)
        }
        val initialForeground = ClawAccessibilityService.getInstance()?.getScreenTree()?.lineSequence()?.firstOrNull().orEmpty()
        assertTrue("APK must be in the background", initialForeground.startsWith("Package: ") && initialForeground != "Package: ${context.packageName}")
        assertFalse("Douyin must not already be open", initialForeground == "Package: com.ss.android.ugc.aweme")
        val message = "测试任务：请打开抖音（包名 com.ss.android.ugc.aweme），读取屏幕确认已进入该应用后，用 finish 告诉我打开结果。"
        val messageId = "channel-routing-test-" + UUID.randomUUID()
        val tools = CopyOnWriteArrayList<String>()
        val answers = CopyOnWriteArrayList<String>()
        val requestIds = CopyOnWriteArrayList<String>()
        val completed = AtomicBoolean(false)
        val launched = AtomicBoolean(false)
        val deliveries = CountDownLatch(1)
        val runs = AtomicInteger(0)
        val allowedTools = setOf("get_screen_info", "get_installed_apps", "find_node_info", "take_screenshot", "open_app", "wait", "finish")
        val actor = TaskOrchestrator(
            agentConfigProvider = { appViewModel.getAgentConfig().copy(maxIterations = 12) },
            onTaskFinished = {}, paused = { false }, recordPreferences = {},
            sessionStore = com.apk.claw.android.agent.runtime.InMemoryTaskSessionStore(),
            accessibilityReady = { ClawAccessibilityService.isRunning() },
            ui = object : TaskUi {
                override fun started(goal: String, channel: Channel) = Unit
                override fun running(round: Int, channel: Channel) = Unit
                override fun finished(failed: Boolean) = Unit
            },
            deliver = { _, answer, _ -> answers.add(answer); if (completed.get() || answer.startsWith("任务已停止") || answer.startsWith("任务未启动")) deliveries.countDown() },
            agentFactory = {
                val actual = AgentServiceFactory.create()
                object : AgentService by actual {
                    override fun executeTask(request: TaskRequest, callback: AgentCallback) {
                        runs.incrementAndGet(); requestIds.add(request.id)
                        assertEquals(message, request.goal)
                        actual.executeTask(request, object : AgentCallback by callback {
                            override fun onToolCall(round: Int, toolId: String, toolName: String, parameters: String) {
                                tools.add(toolId)
                                if (toolId !in allowedTools ||
                                    (toolId == "open_app" && !parameters.contains("com.ss.android.ugc.aweme"))) actual.cancel()
                                callback.onToolCall(round, toolId, toolName, parameters)
                            }
                            override fun onToolResult(round: Int, toolId: String, toolName: String, parameters: String, result: ToolResult) {
                                if (toolId == "open_app" && result.isSuccess) launched.set(true)
                                callback.onToolResult(round, toolId, toolName, parameters, result)
                            }
                            override fun onComplete(round: Int, finalAnswer: String, totalTokens: Int) {
                                completed.set(true); callback.onComplete(round, finalAnswer, totalTokens)
                            }
                            override fun onError(round: Int, error: Exception, totalTokens: Int) {
                                callback.onError(round, error, totalTokens); deliveries.countDown()
                            }
                            override fun onSystemDialogBlocked(round: Int, totalTokens: Int) {
                                callback.onSystemDialogBlocked(round, totalTokens); deliveries.countDown()
                            }
                        })
                    }
                }
            })
        try {
            val entry = ChannelSetup(actor).inboundListener
            entry.onMessageReceived(Channel.WECHAT, message, messageId)
            entry.onMessageReceived(Channel.WECHAT, message, messageId)
            val quickResult = deliveries.await(20, TimeUnit.SECONDS)
            if (!quickResult) {
                // Diagnostic stacks contain method names only, never message bodies or credentials.
                java.io.File(context.filesDir, "channel-test-threads.txt").writeText(
                    Thread.getAllStackTraces().entries.joinToString("\n\n") { (thread, stack) ->
                        "${thread.name}: ${thread.state}\n" + stack.joinToString("\n") { "  at $it" }
                    })
            }
            assertTrue("Channel-to-CLI task timed out", quickResult || deliveries.await(100, TimeUnit.SECONDS))
            val screen = ClawAccessibilityService.getInstance()?.getScreenTree().orEmpty()
            val foreground = screen.lineSequence().firstOrNull().orEmpty()
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("channel_claude_tools", tools.joinToString(",")); putInt("channel_claude_runs", runs.get())
                putString("initial_foreground", initialForeground)
                putString("verified_foreground", foreground); putString("channel_claude_answer", answers.lastOrNull().orEmpty().take(1000))
                putBoolean("external_wechat_message_sent", false)
            })
            assertTrue("CLI task failed: ${answers.lastOrNull()}", completed.get())
            assertTrue("Claude did not request a successful open_app", launched.get())
            assertTrue("Claude did not finish after receiving execution feedback", tools.contains("finish"))
            assertTrue("Unexpected device action", tools.all { it in allowedTools })
            assertTrue("Douyin is not in the actual foreground", foreground == "Package: com.ss.android.ugc.aweme")
            assertTrue("No final feedback reached the channel callback", answers.isNotEmpty())
            assertEquals("A duplicate channel message ran twice", 1, runs.get())
        } finally {
            actor.shutdown()
            val db = TaskRepository.get().writableDatabase
            for (id in requestIds) {
                db.delete("receipts", "task_id=?", arrayOf(id)); db.delete("task_facts", "task_id=?", arrayOf(id)); db.delete("tasks", "id=?", arrayOf(id))
            }
            db.delete("inbound_messages", "message_key=?", arrayOf("WECHAT:$messageId"))
        }
    }
}
