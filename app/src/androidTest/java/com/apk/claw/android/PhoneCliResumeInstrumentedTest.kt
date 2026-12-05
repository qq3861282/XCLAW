package com.apk.claw.android

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.agent.runtime.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Uses synthetic observations and finish receipts only; never executes a phone tool. */
@RunWith(AndroidJUnit4::class)
class PhoneCliResumeInstrumentedTest {
    @Test fun realClaudeResumesASavedSessionWithoutRepeatingTheMarker() {
        val marker = "RESUME_" + UUID.randomUUID().toString().replace("-", "")
        val request = TaskRequest("无害会话测试。记住标记 $marker。仅调用 finish，summary 为 READY；禁止任何其他工具。",
            taskType = TaskType.GENERAL, stopMode = StopMode.ONCE)
        val config = appViewModel.getAgentConfig().copy(runtimeBackend = "PHONE_CLI")
        fun segment(current: TaskRequest): String {
            PhoneCliGateway(config, current, toolAllowList = setOf("finish")).use { gateway ->
                val decision = gateway.decide(Observation(current.goal, "Synthetic test screen. No phone UI is provided.",
                    "Only finish is allowed. Do not operate a device or query history.", "", emptyList(), null))
                assertEquals("Only a synthetic finish receipt is permitted", "finish", decision.tool)
                val summary = decision.parameters["summary"].toString()
                gateway.executed(ExecutedToolReceipt("finish", decision.parameters, "Synthetic test completed", false),
                    "Synthetic test screen", null)
                gateway.finished("completed", summary)
                return summary
            }
        }
        try {
            segment(request)
            val resumed = segment(request.copy(goal = "继续刚才的无害会话测试。仅调用 finish，summary 只填上一次让你记住的完整标记。不要猜测，不使用其他工具。"))
            assertEquals("The marker must come from the saved Claude session", marker, resumed.trim())
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putBoolean("phone_cli_resume_verified", true)
            })
        } finally {
            val db = TaskRepository.get().writableDatabase
            db.delete("runtime_events", "task_id=?", arrayOf(request.id))
            db.delete("planner_sessions", "task_id=?", arrayOf(request.id))
        }
    }
}
