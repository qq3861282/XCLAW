package com.apk.claw.android.agent.runtime

import com.apk.claw.android.channel.feishu.FeishuRoutes
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ConversationMemoryTest {
    @Test fun changingReplyIdsDoesNotChangeTheConversationButOtherPeopleAndAccountsDo() {
        fun route(account: String = "account", chat: String = "chat", sender: String = "sender", message: String = "one") =
            FeishuRoutes.parse(FeishuRoutes.encode(account, chat, sender, message))!!
        assertEquals(route().conversation, route(message = "two").conversation)
        assertNotEquals(route().conversation, route(account = "other").conversation)
        assertNotEquals(route().conversation, route(chat = "other").conversation)
        assertNotEquals(route().conversation, route(sender = "other").conversation)
        assertEquals("one", route().message)
        assertEquals("raw-old-id", FeishuRoutes.replyMessage("raw-old-id"))
        assertNull(FeishuRoutes.parse("feishu-v1:invalid"))
    }
    @Test fun memorySurvivesReopeningAndCannotEscapeItsDirectoryOrLeakToAnotherScope() {
        val dir = Files.createTempDirectory("conversation-test").toFile()
        try {
            val id = FeishuRoutes.digest("one"); val other = FeishuRoutes.digest("two")
            ConversationMemoryStore(dir).save(id, ConversationMemory("summary", listOf("user message")))
            assertEquals("summary", ConversationMemoryStore(dir).load(id).summary)
            assertTrue(ConversationMemoryStore(dir).load(other).recent.isEmpty())
            assertFalse(dir.resolve("$id.tmp").exists())
            try { ConversationMemoryStore(dir).load("../bad"); fail("Path accepted") } catch (_: IllegalArgumentException) { }
        } finally { dir.deleteRecursively() }
    }
}
