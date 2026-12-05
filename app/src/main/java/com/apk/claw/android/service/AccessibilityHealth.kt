package com.apk.claw.android.service

import android.content.ComponentName
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Only connection metadata is recorded; no screen text, credentials, or message contents. */
object AccessibilityHealth {
    fun enabled(context: Context): Boolean {
        val own = ComponentName(context, ClawAccessibilityService::class.java)
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == own }
    }
    private val gson = Gson()
    private var lastState = ""
    private var lastWrite = 0L
    private var lastConnected = 0L
    private var disconnectedAt = 0L
    @Synchronized fun record(context: Context, authorized: Boolean, connected: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val state = if (!authorized) "DISABLED" else if (connected) "CONNECTED" else "DISCONNECTED"
        if (state != lastState) {
            if (connected) { lastConnected = System.currentTimeMillis(); disconnectedAt = 0 }
            else if (authorized) disconnectedAt = now
        }
        if (state == lastState && now - lastWrite < 60_000) return
        val value = mapOf("state" to state, "enabled" to authorized, "connected" to connected,
            "pid" to Process.myPid(), "updatedAt" to System.currentTimeMillis(),
            "lastConnectedAt" to lastConnected,
            "disconnectedForMs" to if (disconnectedAt > 0) now - disconnectedAt else 0)
        val target = File(context.filesDir, "accessibility-health.json")
        val temporary = File(context.filesDir, "accessibility-health.tmp")
        temporary.outputStream().use { out -> out.write(gson.toJson(value).toByteArray()); out.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        lastState = state; lastWrite = now
    }
}
