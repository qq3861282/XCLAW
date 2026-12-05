package com.apk.claw.android

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.agent.*
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.tool.ToolResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Real phone CLI -> MCP -> guarded APK executor -> persisted history -> CLI completion. */
@RunWith(AndroidJUnit4::class)
class PhoneCliInstrumentedTest {
    @Test fun realClaudeCodeUsesPhoneMemoryToolsThroughTheApk() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        val request = TaskRequest("只进行只读测试：调用 get_task_history 查询最近3项历史任务，然后调用 finish 简短说明查询结果。禁止点击、滑动、输入或打开其他应用。")
        val config = appViewModel.getAgentConfig().copy(runtimeBackend = "PHONE_CLI", maxIterations = 8)
        val cancelled = AtomicBoolean(false)
        val tools = mutableListOf<String>()
        var failure: String? = null
        var completed = false
        val timer = Executors.newSingleThreadScheduledExecutor()
        try {
            PhoneCliGateway(config, request).use { gateway ->
                timer.schedule({ cancelled.set(true); gateway.cancel() }, 120, TimeUnit.SECONDS)
                TaskRuntime(request, config, cancelled, gateway).run(object : AgentCallback {
                    override fun onLoopStart(round: Int) = Unit
                    override fun onContent(round: Int, content: String) = Unit
                    override fun onToolCall(round: Int, toolId: String, toolName: String, parameters: String) {
                        if (toolId !in setOf("get_screen_info", "get_task_history", "finish")) { cancelled.set(true); failure = "Unexpected tool: $toolId" }
                        tools.add(toolId)
                    }
                    override fun onToolResult(round: Int, toolId: String, toolName: String, parameters: String, result: ToolResult) = Unit
                    override fun onComplete(round: Int, finalAnswer: String, totalTokens: Int) { completed = true }
                    override fun onError(round: Int, error: Exception, totalTokens: Int) { failure = error.message }
                    override fun onSystemDialogBlocked(round: Int, totalTokens: Int) { failure = "Screen unavailable" }
                })
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("phone_cli_tools", tools.joinToString(",")); putString("phone_cli_failure", failure)
            })
            assertNull(failure)
            assertFalse("CLI test timed out", cancelled.get())
            assertTrue(completed)
            assertTrue(tools.contains("get_task_history"))
            assertEquals("finish", tools.last())
        } finally {
            timer.shutdownNow()
            val db = TaskRepository.get().writableDatabase
            db.delete("receipts", "task_id=?", arrayOf(request.id))
            db.delete("task_facts", "task_id=?", arrayOf(request.id))
            db.delete("tasks", "id=?", arrayOf(request.id))
        }
    }
}
