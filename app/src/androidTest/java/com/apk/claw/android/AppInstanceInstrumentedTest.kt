package com.apk.claw.android

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.tool.impl.OpenAppTool
import com.apk.claw.android.service.ClawAccessibilityService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Opens each instance through its real system picker; no social action. */
@RunWith(AndroidJUnit4::class)
class AppInstanceInstrumentedTest {
    @Test fun mainAndCloneChoicesSelectTheCorrectAndroidUser() {
        appViewModel.pauseAutomation();GuardInstrumentedTest().accessibilityCanReadTheCurrentScreen()
        val automation=InstrumentationRegistry.getInstrumentation().getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun cmd(s:String)=automation.executeShellCommand(s).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { r->r.readText() } }
        for((instance,user) in listOf("clone" to "u999", "main" to "u0")) {
            ClawAccessibilityService.getInstance()!!.pressHome();Thread.sleep(500)
            val result=OpenAppTool().execute(mapOf("package_name" to "com.xingin.xhs","instance" to instance))
            assertTrue("$instance: ${result.error}",result.isSuccess)
            assertTrue("Picker was not actually handled",result.data.orEmpty().contains("system picker selection verified: $instance"))
            val state=cmd("dumpsys activity activities")
            val resumed=state.lines().firstOrNull { it.contains("topResumedActivity=") || it.contains("mResumedActivity") || it.trimStart().startsWith("ResumedActivity:") }.orEmpty()
            assertTrue("Wrong instance: $resumed",resumed.contains(user) && resumed.contains("com.xingin.xhs"))
            InstrumentationRegistry.getInstrumentation().sendStatus(0,Bundle().apply { putString("verified_instance_$instance",resumed) })
        }
    }
}
