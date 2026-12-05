package com.apk.claw.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.apk.claw.android.agent.runtime.*
import com.google.gson.Gson
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

/** Real Android bridge, simulated stalled CLI: test revocation and recovery without phone mutations. */
@RunWith(AndroidJUnit4::class)
class PlannerRecoveryInstrumentedTest {
    private val gson = Gson()
    private fun http(c: Map<String,Any>, path: String, data: Any? = null): Response {
        val r = Request.Builder().url(c["url"].toString()+path).header("Authorization","Bearer ${c["token"]}")
        if (data != null) r.post(gson.toJson(data).toRequestBody("application/json".toMediaType()))
        return OkHttpClient().newCall(r.build()).execute()
    }
    private fun clean(id: String) {
        val db=TaskRepository.get().writableDatabase
        for(t in listOf("receipts","task_facts","planner_sessions","runtime_events")) db.delete(t,"task_id=?",arrayOf(id))
        db.delete("tasks","id=?",arrayOf(id))
    }
    @Test fun stalledPlannerGetsRevokedWhileTaskFactsAndReceiptsSurvive() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        appViewModel.pauseAutomation()
        val request=TaskRequest("持续只读检查，等我通知结束")
        val repo=TaskRepository.get();repo.begin(request);repo.rememberFact("checkpoint-fact")
        repo.receipt(request.id,1,"get_screen_info","a","b",true,"checkpoint-receipt")
        val launches=CopyOnWriteArrayList<Map<String,Any>>()
        val executor=Executors.newCachedThreadPool();val toolResponse=CountDownLatch(1)
        val gateway=PhoneCliGateway(appViewModel.getAgentConfig(),request,1000) { c ->
            launches.add(c)
            if(launches.size==2) executor.submit {
                http(c,"/control/context").use { assertTrue(it.body!!.string().contains("checkpoint-fact")) }
                http(c,"/control/call",mapOf("name" to "get_task_history","arguments" to mapOf("limit" to 1))).use {
                    assertTrue(it.isSuccessful);assertTrue(it.body!!.string().contains("verified-result"));toolResponse.countDown()
                }
            }
        }
        try {
            val decision=executor.submit<ActionDecision> { gateway.decide(Observation(request.goal,"screen","","",emptyList(),null)) }.get(15,TimeUnit.SECONDS)
            assertEquals("get_task_history",decision.tool);assertEquals(2,launches.size)
            assertNotEquals(launches[0]["token"],launches[1]["token"])
            assertEquals(request.id,launches[1]["taskId"]);assertEquals(true,launches[1]["freshSession"])
            http(launches[0],"/control/call",mapOf("name" to "tap","arguments" to mapOf("x" to 1,"y" to 1))).use { assertEquals(401,it.code) }
            gateway.executed(ExecutedToolReceipt("get_task_history",emptyMap(),"verified-result",false),"fresh screen",null)
            assertTrue(toolResponse.await(10,TimeUnit.SECONDS));assertTrue(repo.taskFacts(request.id).contains("checkpoint-fact"))
            assertTrue(repo.recentReceipts(request.id).any { it.contains("checkpoint-receipt") })
        } finally { gateway.close();executor.shutdownNow();repo.finish(request.id,"cancelled",1,0,"test");clean(request.id) }
    }
    @Test fun persistentPlannerFailureIsBoundedAndDoesNotReplayPhoneActions() {
        appViewModel.pauseAutomation()
        val request=TaskRequest("持续只读检查，等我通知结束");val repo=TaskRepository.get();repo.begin(request)
        val count=AtomicInteger()
        val gateway=PhoneCliGateway(appViewModel.getAgentConfig(),request,50) { count.incrementAndGet() }
        try {
            try { gateway.decide(Observation(request.goal,"screen","","",emptyList(),null));fail("Unbounded recovery") }
            catch(e:IllegalStateException) { assertTrue(e.message.orEmpty().contains("连续三次恢复")) }
            assertEquals(4,count.get());assertTrue(repo.recentReceipts(request.id).isEmpty())
        } finally { gateway.close();repo.finish(request.id,"cancelled",0,0,"test");clean(request.id) }
    }
}
