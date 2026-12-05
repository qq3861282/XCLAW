package com.apk.claw.android

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.service.ClawAccessibilityService
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AccessibilityHealthInstrumentedTest {
    @Test fun systemBindingIsPermissionProtectedAndTheForegroundMonitorSeesIt() {
        GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.packageManager.getServiceInfo(ComponentName(context, ClawAccessibilityService::class.java), 0)
        assertTrue(info.exported)
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", info.permission)
        val receiver = context.packageManager.getReceiverInfo(ComponentName(context,
            com.apk.claw.android.service.DebugMaintenanceReceiver::class.java), 0)
        assertEquals("android.permission.DUMP", receiver.permission)
        val health = File(context.filesDir, "accessibility-health.json")
        val limit = android.os.SystemClock.elapsedRealtime() + 15_000
        var json = JSONObject()
        while (android.os.SystemClock.elapsedRealtime() < limit) {
            json = runCatching { JSONObject(health.readText()) }.getOrDefault(JSONObject())
            if (json.optBoolean("connected") && json.optInt("pid") == Process.myPid()) break
            Thread.sleep(100)
        }
        assertTrue(json.optBoolean("enabled"))
        assertTrue(json.optBoolean("connected"))
        assertEquals(Process.myPid(), json.optInt("pid"))
    }
}
