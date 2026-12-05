package com.apk.claw.android

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.channel.feishu.FeishuRoutes
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Synthetic conversation only. No screen, gesture, history tool, or external message. */
@RunWith(AndroidJUnit4::class)
class ContinuousConversationInstrumentedTest {
    @Test fun realConversationSeparatesAnExplicitTaskAnUpdateAndAQuestion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "chat-routing-${UUID.randomUUID()}")
        val requests = mutableListOf<TaskRequest>()
        val planner = ConversationPlanner(ConversationMemoryStore(dir)) { requests.add(it) }
        val config = appViewModel.getAgentConfig().copy(runtimeBackend = "PHONE_CLI")
        val id = FeishuRoutes.digest(UUID.randomUUID().toString())
        try {
            val first = planner.reply(config, id, "请在当前推荐流浏览30分钟。", "没有手机任务。")
            assertEquals("TASK", first.kind)
            val task = TaskIntent.resolve(first.task, null, System.currentTimeMillis())!!
            assertTrue(task.continuous); assertEquals(StopMode.UNTIL_TIME, task.stopMode)
            val state = "任务=在当前推荐流浏览30分钟;运行=true;尚未完成"
            val update = planner.reply(config, id, "负能量的贴纸别评论点赞", state)
            assertEquals("UPDATE", update.kind)
            val answer = planner.reply(config, id, "为什么有时会停下来？我只是在询问原因，不要操作手机。", state)
            assertEquals("ANSWER", answer.kind)
            assertTrue(answer.answer.isNotBlank())
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putBoolean("real_conversation_intent_verified", true) })
        } finally {
            planner.cancel(); dir.deleteRecursively()
            for (r in requests) for (table in listOf("runtime_events", "planner_sessions"))
                TaskRepository.get().writableDatabase.delete(table, "task_id=?", arrayOf(r.id))
        }
    }
    @Test fun differentTurnsResumeOneRealClaudeConversationWhileAutomationIsPaused() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "chat-test-${UUID.randomUUID()}")
        val requests = mutableListOf<TaskRequest>()
        val id = FeishuRoutes.digest(UUID.randomUUID().toString())
        val marker = "CHAT_" + UUID.randomUUID().toString().replace("-", "")
        val config = appViewModel.getAgentConfig().copy(runtimeBackend = "PHONE_CLI")
        val planner = ConversationPlanner(ConversationMemoryStore(dir)) { requests.add(it) }
        try {
            assertTrue(com.apk.claw.android.utils.KVUtils.isAutomationPaused())
            val first = planner.reply(config, id, "普通聊天测试，不操作手机。记住标记 $marker，简单回答记住了。", "没有手机任务。")
            assertEquals("ANSWER", first.kind)
            val second = planner.reply(config, id, "上轮让你记住的随机标记是什么？只告诉我完整标记，不操作手机。", "没有手机任务。")
            assertEquals("ANSWER", second.kind); assertTrue(second.answer.contains(marker))
            assertNotEquals(requests[0].id, requests[1].id)
            fun session(task: String) = TaskRepository.get().readableDatabase.rawQuery(
                "SELECT details FROM runtime_events WHERE task_id=? AND kind='conversation_session' ORDER BY id DESC LIMIT 1", arrayOf(task)).use {
                assertTrue("Controller must report saved session", it.moveToFirst()); JsonParser.parseString(it.getString(0)).asJsonObject
            }
            val initial = session(requests[0].id)
            val resumed = session(requests[1].id)
            assertEquals(initial.get("sessionId").asString, resumed.get("resumedFrom").asString)
            assertEquals(initial.get("sessionId").asString, resumed.get("sessionId").asString)
            assertTrue(ConversationMemoryStore(dir).load(id).recent.size >= 4)
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putBoolean("real_continuous_conversation_verified", true) })
        } finally {
            planner.cancel(); dir.deleteRecursively()
            for (r in requests) for (table in listOf("runtime_events", "planner_sessions"))
                TaskRepository.get().writableDatabase.delete(table, "task_id=?", arrayOf(r.id))
        }
    }
}
