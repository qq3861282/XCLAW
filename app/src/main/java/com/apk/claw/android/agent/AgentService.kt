package com.apk.claw.android.agent

import com.apk.claw.android.agent.runtime.TaskRequest

interface AgentService {
    fun initialize(config: AgentConfig)
    fun updateConfig(config: AgentConfig)
    fun executeTask(request: TaskRequest, callback: AgentCallback)
    fun executeTask(userPrompt: String, callback: AgentCallback) = executeTask(
        com.apk.claw.android.agent.runtime.TaskIntent.resolve(userPrompt, null, System.currentTimeMillis()) ?: TaskRequest(userPrompt), callback)
    fun cancel()
    fun shutdown()
    fun isRunning(): Boolean
}
