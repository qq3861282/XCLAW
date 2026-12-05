package com.apk.claw.android

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.agent.*
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.utils.KVUtils
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Full observe/planner/tool/journal path, restricted to reading local task memory. */
@RunWith(AndroidJUnit4::class)
class MemoryRuntimeInstrumentedTest {
    @Test fun actualPlannerRetrievesSavedHistoryWithoutOperatingThePhone() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        val request = TaskRequest("现在只查询以前的任务历史：必须调用 get_task_history，简短说明查询结果，然后 finish。禁止任何手机界面动作。")
        val config = AgentConfig(apiKey = KVUtils.getLlmApiKey(), baseUrl = KVUtils.getLlmBaseUrl(),
            modelName = KVUtils.getLlmModelName(), provider = LlmProvider.OPENAI, maxIterations = 4,
            systemPrompt = "Read-only memory verification. Only get_task_history and finish are permitted. First call get_task_history with limit 3; after its result call finish with a short summary of what was found. No other tool.")
        val tools = mutableListOf<String>()
        var error: String? = null
        var completed = false
        val cancelled = AtomicBoolean(false)
        val timer = Executors.newSingleThreadScheduledExecutor()
        try {
            ModelGateway(config).use { gateway ->
                timer.schedule({ cancelled.set(true); gateway.cancel() }, 45, TimeUnit.SECONDS)
                TaskRuntime(request, config, cancelled, gateway).run(object : AgentCallback {
                    override fun onLoopStart(round: Int) = Unit
                    override fun onContent(round: Int, content: String) = Unit
                    override fun onToolCall(round: Int, toolId: String, toolName: String, parameters: String) {
                        // Stop before execution if a model ever proposes a mutating action.
                        if (toolId !in setOf("get_task_history", "finish")) { cancelled.set(true); error = "Unexpected action: $toolId" }
                        tools.add(toolId)
                    }
                    override fun onComplete(round: Int, finalAnswer: String, totalTokens: Int) { completed = true }
                    override fun onToolResult(round: Int, toolId: String, toolName: String, parameters: String, result: com.apk.claw.android.tool.ToolResult) = Unit
                    override fun onError(round: Int, failure: Exception, totalTokens: Int) { error = failure.message }
                    override fun onSystemDialogBlocked(round: Int, totalTokens: Int) { error = "Screen unavailable" }
                })
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("attempted_tools", tools.joinToString(",")) })
            assertNull(error)
            assertFalse("Model call exceeded the test budget", cancelled.get())
            assertTrue(completed)
            assertEquals(listOf("get_task_history", "finish"), tools)
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("memory_runtime_tools", tools.joinToString(","))
                putBoolean("phone_ui_actions_executed", false)
            })
        } finally {
            timer.shutdownNow()
            val db = TaskRepository.get().writableDatabase
            db.delete("receipts", "task_id=?", arrayOf(request.id))
            db.delete("task_facts", "task_id=?", arrayOf(request.id))
            db.delete("tasks", "id=?", arrayOf(request.id))
        }
    }
}
