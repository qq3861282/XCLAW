package com.apk.claw.android.channel.wechat

import com.apk.claw.android.channel.*
import com.apk.claw.android.utils.XLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

class WeChatRepairTest {
    @Test fun unsignedMessageIdsCannotOverflowOrBreakThePollingBatch() {
        val decoded = WeChatWire.updates("""{"ret":0,"msgs":[{"message_id":18446744073709551615,"from_user_id":"synthetic-user"}]}""", "")
        val message = decoded.msgs!!.single()
        assertEquals("18446744073709551615",message.messageKey)
        assertNull(message.messageId)
        assertEquals("synthetic-user",WeChatRoutes.recipient(WeChatRoutes.message(account,message),account))
    }
    @Test fun startupAndStopUseTheDocumentedLifecycleEndpointsAndSharedProtocolHeaders() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{\"ret\":0}")); server.enqueue(MockResponse().setBody("{\"ret\":0}"))
            val client = WeChatApiClient(server.url("/").toString(), "synthetic")
            client.notifyStart(); client.notifyStop()
            val start = server.takeRequest(); val stop = server.takeRequest()
            assertEquals("/ilink/bot/msg/notifystart",start.path); assertEquals("/ilink/bot/msg/notifystop",stop.path)
            assertEquals("bot",start.getHeader("iLink-App-Id")); assertEquals("131073",start.getHeader("iLink-App-ClientVersion"))
            client.cancelRequests()
        }
    }
    @Test fun staleBotCredentialsAreReportedAsAuthenticationRequiredAndNotAHealthyConnection() {
        val calls = AtomicInteger(); val paused = CountDownLatch(1)
        val uniqueAccount = WeChatRoutes.account("stale-credential-synthetic")
        val monitor = WeChatMonitor(uniqueAccount, "", { _, _ -> calls.incrementAndGet(); GetUpdatesResp(ret = -14) },
            {}, { _, _ -> fail("Authentication failure dispatched a message") }, {},
            healthChanged = { if (it.state == "AUTH_REQUIRED") paused.countDown() })
        try {
            monitor.start(); assertTrue(paused.await(3,TimeUnit.SECONDS))
            assertFalse(monitor.connected()); assertTrue(WeChatApiClient.isSessionPaused(uniqueAccount)); assertEquals(1,calls.get())
        } finally { monitor.close() }
    }
    @Before fun quiet() { XLog.setDEBUG(false) }
    private val account = WeChatRoutes.account("synthetic-token")
    private fun msg(id: Long, token: String = "synthetic-context") = WeChatMessage(messageId = id, fromUserId = "synthetic-user", contextToken = token)
    @Test fun replyTargetSurvivesTokenRotationAndANewHandler() {
        val route = WeChatRoutes.message(account, msg(1, "old"))
        val reconstructed = WeChatChannelHandler(CoroutineScope(Dispatchers.IO), "synthetic-token", "https://example.invalid", false)
        assertEquals("synthetic-user", reconstructed.resolveToUserId(route))
        assertFalse(route.contains("synthetic-context")); assertFalse(route.contains("old"))
    }
    @Test fun reusedContextDoesNotMergeDifferentCommandsButADuplicateEventIsStable() {
        assertNotEquals(WeChatRoutes.message(account, msg(1)), WeChatRoutes.message(account, msg(2)))
        assertEquals(WeChatRoutes.message(account, msg(1, "old")), WeChatRoutes.message(account, msg(1, "new")))
        assertNull(WeChatRoutes.recipient(WeChatRoutes.message(account, msg(1)), "another-account"))
        assertNull(WeChatRoutes.recipient("wx2.invalid", account))
    }
    @Test fun replacingAllChannelsStopsEvenAnUnhealthyPreviousHandler() {
        var stopped = 0
        val fake = object : ChannelHandler {
            override val channel = Channel.WECHAT
            override fun isConnected() = false
            override fun init() = Unit
            override fun disconnect() { stopped++ }
            override fun reinitFromStorage() = Unit
            override fun sendMessage(content: String, messageID: String) = Unit
            override fun sendImage(imageBytes: ByteArray, messageID: String) = Unit
            override fun sendFile(file: File, messageID: String) = Unit
        }
        val field = ChannelManager.javaClass.getDeclaredField("handlers").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val handlers = field.get(ChannelManager) as MutableMap<Channel, ChannelHandler>
        try {
            ChannelManager.disconnectAll(); handlers[Channel.WECHAT] = fake
            ChannelManager.init(); assertEquals(1, stopped)
        } finally { ChannelManager.disconnectAll() }
    }
    @Test fun httpAndBusinessFailuresCannotBecomeEmptyPollsOrSuccessfulSends() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
            server.enqueue(MockResponse().setBody("{\"ret\":-2,\"errmsg\":\"synthetic\"}"))
            server.enqueue(MockResponse().setBody("{\"ret\":0}"))
            val client = WeChatApiClient(server.url("/").toString(), "synthetic")
            try { client.getUpdates("cursor"); fail("HTTP401 hidden") } catch(e: WeChatApiException) { assertTrue(e.authenticationRequired) }
            try { client.sendMessageJson("{}"); fail("Business failure hidden") } catch(e: WeChatApiException) { assertEquals(-2, e.ret) }
            assertTrue(client.sendMessageJson("{}")); client.cancelRequests()
        }
    }
    @Test fun getUpdatesPreservesTheCursorAndDecodesProtocolMessageIdsExactly() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"ret":0,"get_updates_buf":"next","longpolling_timeout_ms":65000,"msgs":[{"message_id":9007199254740993,"from_user_id":"u","context_token":"c","item_list":[{"type":1,"text_item":{"text":"状态"}}]}]}"""))
            val client = WeChatApiClient(server.url("/").toString(), "synthetic")
            val result = client.getUpdates("saved", 65000)!!
            assertEquals(9007199254740993L, result.msgs!![0].messageId)
            assertEquals("状态", result.msgs!![0].itemList!![0].textItem!!.text)
            assertEquals("next", result.getUpdatesBuf)
            val request = server.takeRequest(); assertTrue(request.body.readUtf8().contains("saved"))
            assertEquals("Bearer synthetic", request.getHeader("Authorization")); client.cancelRequests()
        }
    }
    @Test fun cancellingARealPendingHttpPollExitsPromptlyAndTheClientCannotRestart() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val client = WeChatApiClient(server.url("/").toString(), "synthetic")
            val worker = Executors.newSingleThreadExecutor()
            try {
                val future = worker.submit<Boolean> { try { client.getUpdates(""); false } catch (_: Exception) { true } }
                assertNotNull(server.takeRequest(3, TimeUnit.SECONDS)); client.cancelRequests()
                assertTrue(future.get(3, TimeUnit.SECONDS))
                try { client.getUpdates(""); fail("Retired client restarted") } catch (_: IllegalStateException) { }
                assertEquals(1, server.requestCount)
            } finally { worker.shutdownNow() }
        }
    }
    @Test fun retiringAPollerDuringItsRequestCannotDispatchOrSaveALateResponse() {
        val entered = CountDownLatch(1); val released = CountDownLatch(1); val delivered = AtomicInteger(); val saved = AtomicInteger()
        val monitor = WeChatMonitor(account, "old", { _, _ -> entered.countDown(); released.await(); GetUpdatesResp(ret=0, msgs=listOf(msg(1)), getUpdatesBuf="new") },
            { released.countDown() }, { _, _ -> delivered.incrementAndGet() }, { saved.incrementAndGet() })
        monitor.start(); assertTrue(entered.await(3, TimeUnit.SECONDS)); monitor.close()
        assertFalse(monitor.running()); assertFalse(monitor.connected()); assertEquals(0, delivered.get()); assertEquals(0, saved.get())
    }
    @Test fun transientFailuresRecoverWithoutRebindingAndServerTimeoutIsApplied() {
        val calls = AtomicInteger(); val recovered = CountDownLatch(1); var observedTimeout = 0L
        val monitor = WeChatMonitor(account, "", { _, timeout ->
            when(calls.incrementAndGet()) {
                1 -> throw java.io.InterruptedIOException("synthetic request deadline")
                2 -> GetUpdatesResp(ret=0, longpollingTimeoutMs=65000)
                else -> { observedTimeout = timeout; recovered.countDown(); GetUpdatesResp(ret=0) }
            }
        }, {}, { _, _ -> }, {}, sleep = { Thread.sleep(2) })
        try { monitor.start(); assertTrue(recovered.await(3,TimeUnit.SECONDS)); assertEquals(65000L,observedTimeout); assertTrue(monitor.connected()) }
        finally { monitor.close() }
    }
    @Test fun anHourOfPollingAndContextChangesKeepsOneWorkerAndStableRecipients() {
        var time = 1_000_000L; val count=AtomicInteger(); val done=CountDownLatch(1); val workerIds=mutableSetOf<Long>(); var firstRoute=""
        val monitor = WeChatMonitor(account,"",{_,_->
            workerIds.add(Thread.currentThread().id); val n=count.incrementAndGet()
            if(n>120) { done.countDown(); Thread.sleep(10000) }
            time+=30000; GetUpdatesResp(ret=0,msgs=listOf(msg(n.toLong(),"context-$n")),getUpdatesBuf="cursor-$n")
        },{}, { message,_ ->
            val route=WeChatRoutes.message(account,message); if(firstRoute.isBlank()) firstRoute=route
            assertEquals("synthetic-user",WeChatRoutes.recipient(firstRoute,account))
        },{},clock={time},sleep={})
        try { monitor.start(); assertTrue(done.await(3,TimeUnit.SECONDS)); assertEquals(1,workerIds.size); assertTrue(time>=4_600_000L); assertTrue(monitor.connected()) }
        finally { monitor.close() }
    }
}
