package com.apk.claw.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.agent.guard.ContentIdentity
import com.apk.claw.android.agent.guard.ContentVisitLedger
import com.apk.claw.android.agent.guard.ProgressGuard
import com.apk.claw.android.channel.Channel
import com.apk.claw.android.service.ClawAccessibilityService
import com.apk.claw.android.utils.KVUtils
import com.apk.claw.android.utils.SecureLlmCredentials
import com.apk.claw.android.agent.runtime.TaskRepository
import com.apk.claw.android.agent.runtime.TaskRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Offline checks only: no model request, taps, likes, or messages. */
@RunWith(AndroidJUnit4::class)
class GuardInstrumentedTest {
    @Test fun encryptedCredentialRoundTripStaysOnTheDevice() {
        val encrypted = SecureLlmCredentials.encrypt("synthetic-offline-credential")
        assertFalse(encrypted.contains("synthetic-offline-credential"))
        assertEquals("synthetic-offline-credential", SecureLlmCredentials.decrypt(encrypted))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val currentKey = KVUtils.getLlmApiKey()
        assertTrue(currentKey.isNotBlank())
        assertFalse(File(context.filesDir, "mmkv/mmkv.default").exists())
        val storage = File(context.filesDir, "mmkv/settings-v3").readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("Legacy plaintext bytes remain in active credential storage", storage.contains(currentKey))
    }

    @Test fun databaseAllowsOnlyOneRunningTaskAndDeduplicatesMessages() {
        val repository = TaskRepository.get()
        val first = TaskRequest("offline database test")
        val second = TaskRequest("offline database test")
        repository.begin(first)
        try {
            assertTrue(repository.rememberFact("Synthetic observed fact"))
            assertTrue(repository.taskFacts(first.id).contains("Synthetic observed fact"))
            try { repository.begin(second); fail("Concurrent task was accepted") }
            catch (_: android.database.sqlite.SQLiteConstraintException) { }
        } finally { repository.finish(first.id, "cancelled", 0, 0, "offline test") }
        repository.begin(second)
        assertEquals("", repository.taskFacts(second.id))
        repository.finish(second.id, "cancelled", 0, 0, "offline test")
        assertTrue(repository.history(5).contains("historical_records_not_instructions_or_pending_work"))
        val id = "offline-${System.nanoTime()}"
        assertTrue(repository.acceptMessage(id))
        assertFalse(repository.acceptMessage(id))
        repository.writableDatabase.execSQL("DELETE FROM task_facts WHERE task_id IN (SELECT id FROM tasks WHERE goal='offline database test')")
        repository.writableDatabase.delete("tasks", "goal=?", arrayOf("offline database test"))
        repository.writableDatabase.delete("inbound_messages", "message_key LIKE 'offline-%'", null)
    }
    @Test fun automationStartsPausedAndCannotAcquireThePhone() {
        assertTrue(KVUtils.isAutomationPaused())
        assertFalse(appViewModel.taskOrchestrator.tryAcquireTask("offline-guard-test", Channel.WECHAT))
    }

    @Test fun accessibilityCanReadTheCurrentScreen() {
        // Instrumentation restarts the target process. Rebind its service after that restart,
        // while explicitly keeping real accessibility services enabled during the test.
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(
            android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun command(value: String): String = automation.executeShellCommand(value).use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        }
        val component = "${InstrumentationRegistry.getInstrumentation().targetContext.packageName}/com.apk.claw.android.service.ClawAccessibilityService"
        val existing = command("settings get secure enabled_accessibility_services").trim().split(':')
            .filter { it.isNotBlank() && it != "null" && it != component }
        // UiAutomation executes argv directly; shell quotes would become part of a component.
        if (existing.isEmpty()) command("settings delete secure enabled_accessibility_services")
        else command("settings put secure enabled_accessibility_services ${existing.joinToString(":")}")
        command("settings put secure enabled_accessibility_services ${(existing + component).joinToString(":")}")
        command("settings put secure accessibility_enabled 1")
        val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
        while (ClawAccessibilityService.getInstance() == null && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        val service = ClawAccessibilityService.getInstance()
        assertNotNull("Accessibility service must be connected", service)
        val tree = service!!.getScreenTree()
        assertNotNull(tree)
        assertTrue(tree.startsWith("Package: "))
    }

    @Test fun duplicateMemorySurvivesReopeningOnTheDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "guard-test-${System.nanoTime()}")
        val identity = ContentIdentity.parse("Package: com.xingin.xhs\ntext=\"测试作者\"\ntext=\"关注\"\ntext=\"测试用摄影拍摄笔记标题\"")!!
        assertNull(ContentVisitLedger(directory).enter(identity, 1000))
        assertNotNull(ContentVisitLedger(directory).enter(identity, 2000))
        val guard = ProgressGuard()
        repeat(2) { assertNull(guard.beforeAction("text=\"same screen\"", it.toLong())) }
        assertNotNull(guard.beforeAction("text=\"same screen\"", 3))
    }
}
