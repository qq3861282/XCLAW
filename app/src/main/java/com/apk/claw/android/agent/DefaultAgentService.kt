package com.apk.claw.android.agent

import com.apk.claw.android.agent.runtime.ModelGateway
import com.apk.claw.android.agent.runtime.DecisionGateway
import com.apk.claw.android.agent.runtime.PhoneCliGateway
import com.apk.claw.android.agent.runtime.TaskRepository
import com.apk.claw.android.agent.runtime.TaskRequest
import com.apk.claw.android.agent.runtime.TaskRuntime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One execution worker. Cancellation closes its HTTP call before another task starts. */
class DefaultAgentService : AgentService {
    @Volatile private var config: AgentConfig? = null
    private val executor = Executors.newSingleThreadExecutor()
    private class Run {
        val cancelled = AtomicBoolean(false)
        @Volatile var thread: Thread? = null
        @Volatile var gateway: DecisionGateway? = null
    }
    private val active = AtomicReference<Run?>()
    override fun initialize(config: AgentConfig) { this.config = config; TaskRepository.get() }
    override fun updateConfig(config: AgentConfig) { cancel(); this.config = config }
    override fun isRunning() = active.get() != null
    override fun executeTask(request: TaskRequest, callback: AgentCallback) {
        val snapshot = config ?: run { callback.onError(0, IllegalStateException("Model is not configured"), 0); return }
        val run = Run()
        if (!active.compareAndSet(null, run)) { callback.onError(0, IllegalStateException("Previous task has not stopped yet"), 0); return }
        try {
            executor.submit {
                run.thread = Thread.currentThread()
                try {
                    (if (snapshot.runtimeBackend == "PHONE_CLI") PhoneCliGateway(snapshot, request) else ModelGateway(snapshot)).use { gateway ->
                        run.gateway = gateway
                        if (!run.cancelled.get()) TaskRuntime(request, snapshot, run.cancelled, gateway).run(callback)
                        else callback.onComplete(0, "任务已停止", 0)
                    }
                } catch (e: Exception) { callback.onError(0, e, 0) }
                finally { run.gateway = null; run.thread = null; active.compareAndSet(run, null) }
            }
        } catch (e: Exception) { active.compareAndSet(run, null); callback.onError(0, e, 0) }
    }
    override fun cancel() { active.get()?.let { it.cancelled.set(true); it.gateway?.cancel(); it.thread?.interrupt() } }
    override fun shutdown() {
        cancel()
        val pending = executor.shutdownNow()
        if (pending.isNotEmpty() && active.get()?.thread == null) active.set(null)
    }
}
