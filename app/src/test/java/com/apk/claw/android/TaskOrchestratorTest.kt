package com.apk.claw.android

import com.apk.claw.android.agent.*
import com.apk.claw.android.agent.runtime.TaskRequest
import com.apk.claw.android.agent.runtime.TaskUi
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.channel.Channel
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class TaskOrchestratorTest {
    @Test fun consecutiveMessagesSeeTheTaskCreatedByThePreviousConversationTurn() {
        val fake = FakeAgent(); val store = InMemoryTaskSessionStore()
        val thinking = CountDownLatch(1); val release = CountDownLatch(1); val updated = CountDownLatch(1)
        val sawTask = AtomicBoolean(false)
        fun route(id: String) = com.apk.claw.android.channel.feishu.FeishuRoutes.encode("account", "chat", "sender", id)
        val controller = TaskOrchestrator(agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test", runtimeBackend = "PHONE_CLI") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { true }, accessibilityReady = { true },
            acceptMessage = { true }, sessionStore = store, recordPreferences = {}, ui = silentUi,
            deliver = { _, text, _ -> if (text.contains("要求已保存") && store.load()?.request?.updates?.isNotEmpty() == true) updated.countDown() },
            conversationReply = { _, _, prompt, context ->
                if (prompt == "start") { thinking.countDown(); release.await(3, TimeUnit.SECONDS); ConversationReply("TASK", "", "刷抖音一小时") }
                else { sawTask.set(context.contains("任务=刷抖音一小时")); ConversationReply("UPDATE", "") }
            })
        try {
            controller.submit(Channel.FEISHU, "start", route("one")); assertTrue(thinking.await(3, TimeUnit.SECONDS))
            controller.submit(Channel.FEISHU, "负能量的帖子别评论点赞", route("two")); release.countDown()
            assertTrue(updated.await(4, TimeUnit.SECONDS)); assertTrue(sawTask.get())
            assertTrue(store.load()!!.request.continuous); assertTrue(fake.requests.isEmpty())
        } finally { release.countDown(); controller.shutdown() }
    }
    @Test fun anExplicitOneOffSavedWhilePausedStartsOnceAfterReceptionIsEnabled() {
        val fake = FakeAgent(); val store = InMemoryTaskSessionStore(); val pausedNow = AtomicBoolean(true)
        val saved = CountDownLatch(1)
        val controller = TaskOrchestrator(agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { pausedNow.get() }, accessibilityReady = { true },
            acceptMessage = { true }, sessionStore = store, recordPreferences = {}, ui = silentUi,
            deliver = { _, text, _ -> if (text.contains("要求已保存")) saved.countDown() })
        try {
            controller.submit(Channel.FEISHU, "打开设置", "one")
            assertTrue(saved.await(3, TimeUnit.SECONDS)); assertTrue(store.load()!!.pendingStart)
            assertTrue(fake.requests.isEmpty())
            pausedNow.set(false); controller.recoverIfNeeded()
            assertTrue(fake.firstStarted.await(3, TimeUnit.SECONDS)); assertFalse(store.load()!!.pendingStart)
            fake.busy.set(false); fake.callbacks[0].onComplete(1, "done", 0)
            controller.recoverIfNeeded(); assertFalse(fake.secondStarted.await(300, TimeUnit.MILLISECONDS))
        } finally { controller.shutdown() }
    }
    @Test fun feishuConversationAnswersDoNotCancelAnActiveTaskAndStopRevokesQueuedActions() {
        val fake = FakeAgent(); val store = InMemoryTaskSessionStore()
        val answered = CountDownLatch(1); val thinking = CountDownLatch(1); val release = CountDownLatch(1); val stopped = CountDownLatch(1)
        fun route(id: String) = com.apk.claw.android.channel.feishu.FeishuRoutes.encode("account", "chat", "sender", id)
        val controller = TaskOrchestrator(agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test", runtimeBackend = "PHONE_CLI") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { false }, accessibilityReady = { true },
            acceptMessage = { true }, sessionStore = store, recordPreferences = {}, ui = silentUi,
            deliver = { _, text, _ -> if (text == "chat answer") answered.countDown() else if (text.startsWith("已停止")) stopped.countDown() },
            conversationReply = { _, _, prompt, _ -> when (prompt) {
                "start" -> ConversationReply("TASK", "", "刷抖音一小时")
                "question" -> ConversationReply("ANSWER", "chat answer")
                else -> { thinking.countDown(); release.await(3, TimeUnit.SECONDS); ConversationReply("TASK", "", "打开设置") }
            } })
        try {
            controller.submit(Channel.FEISHU, "start", route("one")); assertTrue(fake.firstStarted.await(3, TimeUnit.SECONDS))
            controller.submit(Channel.FEISHU, "question", route("two")); assertTrue(answered.await(3, TimeUnit.SECONDS))
            assertEquals(1, fake.cancellation.count)
            controller.submit(Channel.FEISHU, "slow new task", route("three")); assertTrue(thinking.await(3, TimeUnit.SECONDS))
            controller.submit(Channel.FEISHU, "停止", route("four")); assertTrue(stopped.await(3, TimeUnit.SECONDS))
            fake.busy.set(false); release.countDown()
            assertFalse(fake.secondStarted.await(400, TimeUnit.MILLISECONDS)); assertFalse(store.load()!!.active)
        } finally { release.countDown(); controller.shutdown() }
    }
    @Test fun actualFeishuQuestionCannotCancelTheTaskAndPreferenceKeepsItsIdentity() {
        val fake = FakeAgent(); val store = InMemoryTaskSessionStore(); val statusSent = CountDownLatch(1)
        val controller = TaskOrchestrator(agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { false }, accessibilityReady = { true },
            acceptMessage = { true }, sessionStore = store, recordPreferences = {}, ui = silentUi,
            deliver = { _, text, _ -> if (text.contains("最近动作")) statusSent.countDown() })
        try {
            controller.submit(Channel.FEISHU, "刷抖音一小时", "start")
            assertTrue(fake.firstStarted.await(3, TimeUnit.SECONDS))
            controller.submit(Channel.FEISHU, "为啥停下来了？", "question")
            assertTrue(statusSent.await(3, TimeUnit.SECONDS))
            assertEquals(1, fake.cancellation.count)
            controller.submit(Channel.FEISHU, "负能量的贴纸别评论点赞", "preference")
            assertTrue(fake.cancellation.await(3, TimeUnit.SECONDS))
            fake.busy.set(false); fake.callbacks[0].onComplete(1, "retired worker", 0)
            assertTrue(fake.secondStarted.await(3, TimeUnit.SECONDS))
            assertEquals(fake.requests[0].id, fake.requests[1].id)
            assertEquals(fake.requests[0].deadlineAt, fake.requests[1].deadlineAt)
            assertTrue(fake.requests[1].continuous)
            assertTrue(fake.requests[1].goal.contains("别评论点赞"))
        } finally { controller.shutdown() }
    }
    @Test fun notificationFailureCannotRewriteTheActualTaskOutcomeOrRunItAgain() {
        val fake = FakeAgent(); val store = InMemoryTaskSessionStore(); val finished = CountDownLatch(1)
        val controller = TaskOrchestrator(agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test") },
            onTaskFinished = { finished.countDown() }, agentFactory = { fake }, paused = { false }, accessibilityReady = { true },
            acceptMessage = { true }, sessionStore = store, recordPreferences = {}, ui = silentUi, deliver = { _, _, _ -> },
            deliverFinal = { _, _, _, _ -> throw java.io.IOException("synthetic storage failure") })
        try {
            controller.submit(Channel.WECHAT, "检查状态", "unique")
            assertTrue(fake.firstStarted.await(3, TimeUnit.SECONDS)); fake.busy.set(false)
            fake.callbacks[0].onComplete(1, "真实完成结果", 0)
            assertTrue(finished.await(3, TimeUnit.SECONDS)); assertEquals("真实完成结果", store.load()!!.outcome)
            assertFalse(store.load()!!.active); assertEquals(1, fake.requests.size)
        } finally { controller.shutdown() }
    }
    @Test fun aStopWithAReusedWechatReplyTokenStillStopsTheTask() {
        val fake = FakeAgent(); val stopped = CountDownLatch(1); val seen = mutableSetOf<String>()
        val account = com.apk.claw.android.channel.wechat.WeChatRoutes.account("synthetic")
        fun route(id: Long) = com.apk.claw.android.channel.wechat.WeChatRoutes.message(account,
            com.apk.claw.android.channel.wechat.WeChatMessage(messageId = id, fromUserId = "test-user", contextToken = "same-context"))
        val controller = TaskOrchestrator(agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { false }, accessibilityReady = { true },
            acceptMessage = { seen.add(it) }, sessionStore = InMemoryTaskSessionStore(), recordPreferences = {}, ui = silentUi,
            deliver = { _, text, _ -> if (text.startsWith("已停止")) stopped.countDown() })
        try {
            controller.submit(Channel.WECHAT, "持续等待用户指令", route(1)); assertTrue(fake.firstStarted.await(3, TimeUnit.SECONDS))
            controller.submit(Channel.WECHAT, "停止", route(2)); assertTrue(stopped.await(3, TimeUnit.SECONDS))
            assertEquals(0, fake.cancellation.count)
        } finally { fake.busy.set(false); controller.shutdown() }
    }
    private val silentUi = object : TaskUi {
        override fun started(goal: String, channel: Channel) = Unit
        override fun running(round: Int, channel: Channel) = Unit
        override fun finished(failed: Boolean) = Unit
    }
    private class FakeAgent : AgentService {
        val busy = AtomicBoolean(false)
        val firstStarted = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val cancellation = CountDownLatch(1)
        val requests = Collections.synchronizedList(mutableListOf<TaskRequest>())
        val callbacks = Collections.synchronizedList(mutableListOf<AgentCallback>())
        override fun initialize(config: AgentConfig) = Unit
        override fun updateConfig(config: AgentConfig) = Unit
        override fun executeTask(request: TaskRequest, callback: AgentCallback) {
            assertFalse("Two workers owned the phone", busy.getAndSet(true))
            requests.add(request); callbacks.add(callback)
            if (requests.size == 1) firstStarted.countDown() else secondStarted.countDown()
        }
        override fun cancel() { if (busy.get()) cancellation.countDown() }
        override fun shutdown() { busy.set(false) }
        override fun isRunning() = busy.get()
    }

    @Test fun aCorrectionStopsTheOldWorkerAndCannotResumeItsSpecificTarget() {
        val fake = FakeAgent()
        val messages = Collections.synchronizedList(mutableListOf<String>())
        val complete = CountDownLatch(1)
        val seen = Collections.synchronizedSet(mutableSetOf<String>())
        val ui = object : TaskUi {
            override fun started(goal: String, channel: Channel) = Unit
            override fun running(round: Int, channel: Channel) = Unit
            override fun finished(failed: Boolean) = Unit
        }
        val controller = TaskOrchestrator(
            agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "claude-test") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { false }, accessibilityReady = { true },
            acceptMessage = { seen.add(it) }, recordPreferences = {}, ui = ui,
            sessionStore = com.apk.claw.android.agent.runtime.InMemoryTaskSessionStore(),
            deliver = { _, text, _ -> messages.add(text); if (text == "new task finished") complete.countDown() }
        )
        try {
            controller.submit(Channel.WECHAT, "刷小红书6小时，旧目标作者的冰箱帖子", "first")
            assertTrue(fake.firstStarted.await(3, TimeUnit.SECONDS))
            controller.submit(Channel.WECHAT, "禁止搜索，不看产品，只看摄影拍摄", "correction")
            assertTrue(fake.cancellation.await(3, TimeUnit.SECONDS))
            assertFalse("New worker started before old worker stopped", fake.secondStarted.await(250, TimeUnit.MILLISECONDS))
            fake.busy.set(false)
            fake.callbacks[0].onComplete(10, "old incorrect completion", 0)
            assertTrue(fake.secondStarted.await(3, TimeUnit.SECONDS))
            assertFalse(fake.requests[1].goal.contains("旧目标作者"))
            assertTrue(fake.requests[1].goal.contains("禁止搜索"))
            assertEquals(fake.requests[0].deadlineAt, fake.requests[1].deadlineAt)
            assertFalse(messages.contains("old incorrect completion"))
            controller.submit(Channel.WECHAT, "禁止搜索，不看产品，只看摄影拍摄", "correction")
            fake.busy.set(false)
            fake.callbacks[1].onComplete(1, "new task finished", 0)
            assertTrue(complete.await(3, TimeUnit.SECONDS))
            assertEquals(2, fake.requests.size)
        } finally { controller.shutdown() }
    }

    @Test fun statusDoesNotInterruptAndFollowUpsKeepTheSameTaskAndDeadline() {
        val fake = FakeAgent(); val store = InMemoryTaskSessionStore()
        val statusSent = CountDownLatch(1); val stopped = CountDownLatch(1)
        val controller = TaskOrchestrator(
            agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { false }, accessibilityReady = { true },
            acceptMessage = { true }, sessionStore = store, recordPreferences = {}, ui = silentUi,
            deliver = { _, text, _ ->
                if (text.contains("最近动作")) statusSent.countDown()
                if (text.startsWith("已停止")) stopped.countDown()
            })
        try {
            controller.submit(Channel.WECHAT, "刷小红书2小时", "start")
            assertTrue(fake.firstStarted.await(3, TimeUnit.SECONDS))
            controller.submit(Channel.WECHAT, "还有多久", "status")
            assertTrue(statusSent.await(3, TimeUnit.SECONDS)); assertEquals(1, fake.cancellation.count)
            controller.submit(Channel.WECHAT, "继续别停，记得看评论", "update")
            assertTrue(fake.cancellation.await(3, TimeUnit.SECONDS))
            fake.busy.set(false); fake.callbacks[0].onComplete(60, "obsolete", 0)
            assertTrue(fake.secondStarted.await(3, TimeUnit.SECONDS))
            assertEquals(fake.requests[0].id, fake.requests[1].id)
            assertEquals(fake.requests[0].deadlineAt, fake.requests[1].deadlineAt)
            assertTrue(fake.requests[1].browsing)
            controller.submit(Channel.WECHAT, "可以停了", "stop")
            assertTrue(stopped.await(3, TimeUnit.SECONDS)); assertFalse(store.load()!!.active)
            fake.busy.set(false)
        } finally { controller.shutdown() }
    }

    @Test fun aSavedActiveTaskIsRecoveredAndAStoppedTaskIsNot() {
        val store = InMemoryTaskSessionStore()
        val request = TaskIntent.resolve("一直刷抖音", null, System.currentTimeMillis())!!
        store.save(TaskSession(request, "WECHAT", "saved-message", true))
        val fake = FakeAgent()
        val controller = TaskOrchestrator(
            agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { false }, accessibilityReady = { true },
            sessionStore = store, recordPreferences = {}, ui = silentUi, deliver = { _, _, _ -> })
        try {
            controller.recoverIfNeeded(); assertTrue(fake.firstStarted.await(3, TimeUnit.SECONDS))
            assertEquals(request.id, fake.requests.single().id)
            controller.cancelCurrentTask(); fake.busy.set(false)
            controller.recoverIfNeeded()
            assertFalse(fake.secondStarted.await(250, TimeUnit.MILLISECONDS))
            assertFalse(store.load()!!.active)
        } finally { controller.shutdown() }
    }

    @Test fun stopDuringPreferenceWritingCannotBeUndoneByThePendingInstruction() {
        val fake = FakeAgent(); val writing = CountDownLatch(1); val release = CountDownLatch(1)
        val store = InMemoryTaskSessionStore()
        val controller = TaskOrchestrator(
            agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { false }, accessibilityReady = { true },
            acceptMessage = { true }, sessionStore = store,
            recordPreferences = { writing.countDown(); release.await(3, TimeUnit.SECONDS) }, ui = silentUi,
            deliver = { _, _, _ -> })
        try {
            controller.submit(Channel.WECHAT, "一直刷小红书", "pending")
            assertTrue(writing.await(3, TimeUnit.SECONDS))
            controller.cancelCurrentTask(); release.countDown()
            assertFalse(fake.firstStarted.await(250, TimeUnit.MILLISECONDS)); assertNull(store.load())
        } finally { release.countDown(); controller.shutdown() }
    }

    @Test fun anExpiredSavedTaskReportsTimeCompletionWithoutStartingAWorker() {
        val store = InMemoryTaskSessionStore(); val fake = FakeAgent(); val reported = CountDownLatch(1)
        val request = TaskRequest("刷小红书", deadlineAt = System.currentTimeMillis() - 1000)
        store.save(TaskSession(request, "WECHAT", "expired", true))
        val controller = TaskOrchestrator(
            agentConfigProvider = { AgentConfig("synthetic", "https://example.invalid", "test") },
            onTaskFinished = {}, agentFactory = { fake }, paused = { false }, accessibilityReady = { true },
            sessionStore = store, recordPreferences = {}, ui = silentUi,
            deliver = { _, text, _ -> if (text.contains("指定结束时间")) reported.countDown() })
        try {
            controller.recoverIfNeeded(); assertTrue(reported.await(3, TimeUnit.SECONDS))
            assertTrue(fake.requests.isEmpty()); assertFalse(store.load()!!.active)
        } finally { controller.shutdown() }
    }
}
