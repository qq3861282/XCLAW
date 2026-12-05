package com.apk.claw.android

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.agent.*
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.channel.Channel
import com.apk.claw.android.channel.ChannelSetup
import com.apk.claw.android.tool.ToolResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real phone Claude/MiniMax sessions, real MCP and executor; only history reads are allowed. */
@RunWith(AndroidJUnit4::class)
class ContinuousPhoneCliInstrumentedTest {
    @Test fun realClaudeHandsOffTheSameContinuousTaskAndAChannelStopEndsIt() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        appViewModel.pauseAutomation()
        val messageId = "continuous-cli-test-" + UUID.randomUUID()
        val stopId = "continuous-cli-stop-" + UUID.randomUUID()
        val historyCalls = AtomicInteger(); val progressed = CountDownLatch(1); val stopped = CountDownLatch(1)
        val workerEnded = CountDownLatch(1); val failures = mutableListOf<String>(); var taskId = ""
        val allowed = setOf("get_task_history", "get_screen_info", "wait", "finish")
        val actor = TaskOrchestrator(
            agentConfigProvider = { appViewModel.getAgentConfig().copy(maxIterations = 1) }, onTaskFinished = {},
            paused = { false }, recordPreferences = {}, sessionStore = InMemoryTaskSessionStore(),
            ui = object : TaskUi {
                override fun started(goal: String, channel: Channel) = Unit
                override fun running(round: Int, channel: Channel) = Unit
                override fun finished(failed: Boolean) = Unit
            },
            deliver = { _, answer, _ -> if (answer.startsWith("已停止")) stopped.countDown() },
            agentFactory = {
                val actual = AgentServiceFactory.create()
                object : AgentService by actual {
                    override fun executeTask(request: TaskRequest, callback: AgentCallback) {
                        taskId = request.id; assertEquals(StopMode.UNTIL_STOP, request.stopMode)
                        actual.executeTask(request, object : AgentCallback by callback {
                            override fun onToolCall(round: Int, toolId: String, toolName: String, parameters: String) {
                                if (toolId !in allowed) { failures.add("Unexpected action: $toolId"); actual.cancel(); progressed.countDown() }
                                callback.onToolCall(round, toolId, toolName, parameters)
                            }
                            override fun onToolResult(round: Int, toolId: String, toolName: String, parameters: String, result: ToolResult) {
                                if (toolId == "get_task_history" && result.isSuccess && historyCalls.incrementAndGet() >= 3) progressed.countDown()
                                callback.onToolResult(round, toolId, toolName, parameters, result)
                            }
                            override fun onComplete(round: Int, finalAnswer: String, totalTokens: Int) {
                                callback.onComplete(round, finalAnswer, totalTokens); workerEnded.countDown()
                            }
                            override fun onError(round: Int, error: Exception, totalTokens: Int) {
                                failures.add(error.message.orEmpty()); callback.onError(round, error, totalTokens)
                                progressed.countDown(); workerEnded.countDown()
                            }
                        })
                    }
                }
            })
        try {
            val entry = ChannelSetup(actor).inboundListener
            entry.onMessageReceived(Channel.WECHAT,
                "只读长任务验收：持续查询任务历史，等我通知再结束。每个Claude规划会话只调用一次get_task_history(limit=1)，收到结果后用一句话汇报本段进度并结束本段输出，不调用finish，由APK交接下一段。禁止点击、滑动、输入或打开其他应用。", messageId)
            assertTrue("Real CLI handoff timed out", progressed.await(120, TimeUnit.SECONDS))
            assertTrue("Real CLI failed: $failures", failures.isEmpty())
            assertTrue(historyCalls.get() >= 3)
            val sessions = TaskRepository.get().plannerSessionCount(taskId)
            assertTrue("The real CLI did not hand off between planner sessions", sessions >= 3)
            entry.onMessageReceived(Channel.WECHAT, "可以停了", stopId)
            assertTrue("Stop acknowledgement missing", stopped.await(10, TimeUnit.SECONDS))
            assertTrue("The actual CLI worker did not stop", workerEnded.await(15, TimeUnit.SECONDS))
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putInt("continuous_cli_history_calls", historyCalls.get()); putInt("continuous_cli_planner_sessions", sessions)
                putBoolean("continuous_cli_channel_stop_verified", true); putBoolean("external_messages_sent", false)
            })
        } finally {
            actor.shutdown()
            val db = TaskRepository.get().writableDatabase
            for (table in listOf("receipts", "task_facts", "planner_sessions")) db.delete(table, "task_id=?", arrayOf(taskId))
            db.delete("tasks", "id=?", arrayOf(taskId))
            for (id in listOf(messageId, stopId)) db.delete("inbound_messages", "message_key=?", arrayOf("WECHAT:$id"))
        }
    }
}
