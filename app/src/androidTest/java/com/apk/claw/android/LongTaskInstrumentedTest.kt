package com.apk.claw.android

import android.content.ContentValues
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.agent.*
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.tool.ToolResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

/** Real Android runtime and database, with a deterministic planner and read-only tools. */
@RunWith(AndroidJUnit4::class)
class LongTaskInstrumentedTest {
    private class Outcome : AgentCallback {
        var answer = ""; var failure: String? = null; var finalRound = 0
        override fun onLoopStart(round: Int) = Unit
        override fun onContent(round: Int, content: String) = Unit
        override fun onToolCall(round: Int, toolId: String, toolName: String, parameters: String) = Unit
        override fun onToolResult(round: Int, toolId: String, toolName: String, parameters: String, result: ToolResult) = Unit
        override fun onComplete(round: Int, finalAnswer: String, totalTokens: Int) { answer = finalAnswer; finalRound = round }
        override fun onError(round: Int, error: Exception, totalTokens: Int) { failure = error.message; finalRound = round }
        override fun onSystemDialogBlocked(round: Int, totalTokens: Int) { failure = "Screen unavailable" }
    }
    private fun config() = appViewModel.getAgentConfig().copy(maxIterations = 2)
    private fun clean(request: TaskRequest) {
        val db = TaskRepository.get().writableDatabase
        for (table in listOf("receipts", "task_facts", "planner_sessions")) db.delete(table, "task_id=?", arrayOf(request.id))
        db.delete("tasks", "id=?", arrayOf(request.id))
    }
    private abstract class Planner : DecisionGateway {
        override fun cancel() = Unit
        override fun close() = Unit
    }

    @Test fun continuousTaskPassesBothSixtyAndOneHundredActionsUntilStopped() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        val request = TaskRequest("只读长任务内核验收", stopMode = StopMode.UNTIL_STOP)
        val cancelled = AtomicBoolean(false); var calls = 0; var executed = 0; val outcome = Outcome()
        val planner = object : Planner() {
            override fun decide(observation: Observation): ActionDecision {
                calls++; if (calls == 126) cancelled.set(true)
                return ActionDecision("get_task_history", mapOf("limit" to 1))
            }
            override fun executed(receipt: ExecutedToolReceipt, screen: String, imageBase64: String?) {
                assertFalse(receipt.failed); executed++
            }
        }
        try {
            TaskRuntime(request, config(), cancelled, planner).run(outcome)
            assertNull(outcome.failure); assertEquals(125, executed); assertTrue(cancelled.get())
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putInt("continuous_actions_verified", executed) })
        } finally { clean(request) }
    }

    @Test fun anEarlyFinishIsARejectedCheckpointAndWorkContinues() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        val request = TaskRequest("只读长任务分段验收", stopMode = StopMode.UNTIL_STOP)
        val cancelled = AtomicBoolean(false); var calls = 0; val receipts = mutableListOf<ExecutedToolReceipt>(); val outcome = Outcome()
        val planner = object : Planner() {
            override fun decide(observation: Observation): ActionDecision {
                calls++
                if (calls == 1) return ActionDecision("finish", mapOf("summary" to "100次到了", "status" to "blocked"))
                if (calls == 3) cancelled.set(true)
                return ActionDecision("get_task_history", mapOf("limit" to 1))
            }
            override fun executed(receipt: ExecutedToolReceipt, screen: String, imageBase64: String?) { receipts.add(receipt) }
        }
        try {
            TaskRuntime(request, config(), cancelled, planner).run(outcome)
            assertNull(outcome.failure); assertEquals(2, receipts.size)
            assertEquals("finish", receipts[0].name); assertTrue(receipts[0].failed)
            assertTrue(receipts[0].result.contains("内部次数不是"))
            assertEquals("get_task_history", receipts[1].name); assertFalse(receipts[1].failed)
        } finally { clean(request) }
    }

    @Test fun aTimedTaskEndsAtItsDeadlineRatherThanItsSmallIterationBudget() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        val request = TaskRequest("只读定时任务验收", deadlineAt = System.currentTimeMillis() + 2500)
        val outcome = Outcome(); var executed = 0
        val planner = object : Planner() {
            override fun decide(observation: Observation) = ActionDecision("wait", mapOf("duration_ms" to 40))
            override fun executed(receipt: ExecutedToolReceipt, screen: String, imageBase64: String?) { executed++ }
        }
        try {
            TaskRuntime(request, config(), AtomicBoolean(false), planner).run(outcome)
            assertNull(outcome.failure); assertTrue(outcome.answer.contains("指定时限"))
            assertTrue("The internal limit still ended the task", executed > 2)
            assertTrue(System.currentTimeMillis() >= request.deadlineAt)
        } finally { clean(request) }
    }

    @Test fun taskFactsAndRoundsSurviveAPlannerHandoffForTheSameTask() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        val request = TaskRequest("只读任务交接验收", stopMode = StopMode.UNTIL_STOP)
        try {
            val stopped = AtomicBoolean(false); var firstCalls = 0
            TaskRuntime(request, config(), stopped, object : Planner() {
                override fun decide(observation: Observation): ActionDecision {
                    if (++firstCalls == 2) stopped.set(true)
                    return ActionDecision("remember_task_fact", mapOf("fact" to "Synthetic handoff fact"))
                }
            }).run(Outcome())
            val oldRound = TaskRepository.get().lastRound(request.id)
            val secondStopped = AtomicBoolean(false); var observedMemory = false; var calls = 0
            val outcome = Outcome()
            TaskRuntime(request.copy(goal = request.goal + "，继续"), config(), secondStopped, object : Planner() {
                override fun decide(observation: Observation): ActionDecision {
                    observedMemory = observation.taskFacts.contains("Synthetic handoff fact") && observation.receipts.isNotEmpty()
                    if (++calls == 2) secondStopped.set(true)
                    return ActionDecision("get_task_history", mapOf("limit" to 1))
                }
            }).run(outcome)
            assertNull(outcome.failure); assertTrue(observedMemory); assertTrue(outcome.finalRound > oldRound)
        } finally { clean(request) }
    }

    @Test fun stoppingRuleAndFollowUpsRoundTripThroughThePhoneDatabase() {
        val db = TaskRepository.get().writableDatabase
        val saved = db.rawQuery("SELECT state_json FROM task_session WHERE slot=1", null).use { if (it.moveToFirst()) it.getString(0) else null }
        val initial = TaskIntent.resolve("刷小红书2小时", null, System.currentTimeMillis())!!
        val updated = TaskIntent.resolve("继续别停，记得看评论", initial, System.currentTimeMillis())!!
        try {
            TaskRepository.get().saveSession(TaskSession(updated, "WECHAT", "synthetic-state-test", false))
            val restored = TaskRepository.get().loadSession()!!
            assertEquals(initial.id, restored.request.id); assertTrue(restored.request.browsing)
            assertEquals(initial.deadlineAt, restored.request.deadlineAt)
            assertEquals(StopMode.UNTIL_TIME, restored.request.stopMode); assertTrue(restored.request.goal.contains("看评论"))
        } finally {
            if (saved == null) db.delete("task_session", "slot=1", null)
            else db.update("task_session", ContentValues().apply { put("state_json", saved) }, "slot=1", null)
        }
    }
}
