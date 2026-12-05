package com.apk.claw.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.apk.claw.android.agent.*
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.channel.*
import com.apk.claw.android.channel.wechat.*
import com.apk.claw.android.utils.KVUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** No UI gestures, application launches, model calls, or outbound WeChat sends. */
@RunWith(AndroidJUnit4::class)
class WeChatRepairInstrumentedTest {
    @Test fun aFinalResultSurvivesStorageReloadOnAndroidAndIsRetriedWithFreshContext() {
        val file = java.io.File(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "instrumented-final-outbox.json")
        file.delete()
        try {
            val first = FinalResultOutbox(file)
            first.enqueue("synthetic-account", "synthetic-user", "synthetic-task", "模拟任务结束结果")
            first.failed(first.claim("synthetic-account").single(), true)
            val restored = FinalResultOutbox(file)
            assertEquals(1, restored.pending("synthetic-account")); assertTrue(restored.claim("synthetic-account").isEmpty())
            restored.accepted(restored.claim("synthetic-account", "synthetic-user", true).single())
            assertEquals(0, FinalResultOutbox(file).pending("synthetic-account"))
        } finally { file.delete(); java.io.File(file.path + ".tmp").delete() }
    }
    @Test fun upgradePreservesConfigurationAndKeepsDeviceExecutionPaused() {
        assertTrue(KVUtils.isAutomationPaused())
        assertTrue(KVUtils.hasLlmConfig())
        assertTrue(KVUtils.getWechatBotToken().isNotBlank())
        assertFalse(ClawApplication.appViewModelInstance.isTaskRunning())
        println("wechat_repair_automation_paused=true; configurations_present=true")
    }
    @Test fun repeatedStartupKeepsOneRealWechatMonitor() {
        assertTrue(KVUtils.isAutomationPaused())
        repeat(8) { ClawApplication.appViewModelInstance.afterInit() }
        val deadline = System.currentTimeMillis() + 10_000
        fun workers() = Thread.getAllStackTraces().keys.count { it.name == "wechat-monitor" && it.isAlive }
        while (workers() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(100)
        assertEquals(1, workers())
        assertFalse(ClawApplication.appViewModelInstance.isTaskRunning())
        println("wechat_repair_startup_calls=8; monitor_threads=${workers()}")
    }
    @Test fun aRecreatedReplyRouterDoesNotNeedTheOldContextToken() {
        val account = WeChatRoutes.account(KVUtils.getWechatBotToken())
        val route = WeChatRoutes.message(account, WeChatMessage(messageId = 1, fromUserId = "synthetic-local-user", contextToken = "old"))
        val handler = WeChatChannelHandler(CoroutineScope(Dispatchers.IO), KVUtils.getWechatBotToken(), KVUtils.getWechatApiBaseUrl(), false)
        try { assertEquals("synthetic-local-user", handler.resolveToUserId(route)) }
        finally { handler.disconnect() }
    }
    @Test fun channelCommandsCannotStartAnExecutorWhilePaused() {
        val replies = CountDownLatch(1); val factories = AtomicInteger(); val store = InMemoryTaskSessionStore()
        val ui = object : TaskUi {
            override fun started(goal: String, channel: Channel) = Unit
            override fun running(round: Int, channel: Channel) = Unit
            override fun finished(failed: Boolean) = Unit
        }
        val controller = TaskOrchestrator(agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "synthetic") },
            onTaskFinished = {}, agentFactory = { factories.incrementAndGet(); error("No phone executor is allowed") },
            paused = { true }, accessibilityReady = { true }, acceptMessage = { true }, sessionStore = store,
            recordPreferences = {}, ui = ui, deliver = { _, text, _ -> if (text.contains("暂停")) replies.countDown() })
        try {
            controller.submit(Channel.WECHAT, "打开系统设置", "synthetic-local-message")
            assertTrue(replies.await(5, TimeUnit.SECONDS)); controller.recoverIfNeeded()
            assertEquals(0, factories.get()); assertFalse(controller.isTaskRunning()); assertFalse(store.load()!!.active)
        } finally { controller.shutdown() }
        println("wechat_repair_phone_actions=0; model_calls=0; external_messages=0")
    }
}
