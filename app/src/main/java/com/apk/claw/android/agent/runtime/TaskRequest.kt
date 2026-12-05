package com.apk.claw.android.agent.runtime

import java.util.UUID

data class TaskRequest(
    val goal: String,
    val id: String = UUID.randomUUID().toString(),
    val deadlineAt: Long = 0L,
    val taskType: TaskType = TaskIntent.taskType(goal),
    val stopMode: StopMode = TaskIntent.stopMode(goal, deadlineAt, taskType),
    val startedAt: Long = System.currentTimeMillis(),
    val baseGoal: String = goal,
    val updates: List<String> = emptyList(),
    val conversationId: String = "",
    val chatOnly: Boolean = false
) {
    val continuous: Boolean get() = stopMode != StopMode.ONCE
    val browsing: Boolean get() = taskType == TaskType.BROWSING
    fun shouldContinue(now: Long): Boolean = when (stopMode) {
        StopMode.ONCE -> false
        StopMode.UNTIL_STOP -> true
        StopMode.UNTIL_TIME -> now < deadlineAt
    }
    fun stoppingRule(now: Long): String = when (stopMode) {
        StopMode.ONCE -> "完成当前目标后结束。"
        StopMode.UNTIL_STOP -> "持续执行，只有用户明确停止或遇到真实阻塞才结束；内部轮数不是停止条件。"
        StopMode.UNTIL_TIME -> "按指定时长执行，还剩${((deadlineAt - now).coerceAtLeast(0) + 59_999) / 60_000}分钟；内部轮数不是停止条件。"
    }
    fun userStoppingRule(now: Long): String = when (stopMode) {
        StopMode.ONCE -> "完成当前目标后结束。"
        StopMode.UNTIL_STOP -> "将持续执行，直到你说停止。"
        StopMode.UNTIL_TIME -> "将按指定时长执行，还剩${((deadlineAt - now).coerceAtLeast(0) + 59_999) / 60_000}分钟。"
    }
}

enum class TaskType { GENERAL, BROWSING }
enum class StopMode { ONCE, UNTIL_TIME, UNTIL_STOP }

data class ActionDecision(
    val tool: String?,
    val parameters: Map<String, Any> = emptyMap(),
    val message: String = "",
    val tokens: Int = 0
)

data class ExecutedToolReceipt(val name: String, val parameters: Map<String, Any>, val result: String, val failed: Boolean)

data class Observation(
    val goal: String,
    val screen: String,
    val policy: String,
    val visited: String,
    val receipts: List<String>,
    val restriction: String?,
    val imageBase64: String? = null,
    val remainingMillis: Long = 100_000L,
    val taskFacts: String = "",
    val lastToolObservation: String = "",
    val previousTool: ExecutedToolReceipt? = null,
    val stoppingRule: String = "完成当前目标后结束。",
    val stopMode: StopMode = StopMode.ONCE,
    val deadlineAt: Long = 0L
)
