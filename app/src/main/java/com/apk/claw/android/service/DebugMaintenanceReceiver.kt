package com.apk.claw.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.apk.claw.android.BuildConfig
import org.json.JSONObject
import java.io.File

/** Shell-only diagnostic, protected by DUMP in the manifest; not available to normal apps. */
class DebugMaintenanceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG) return
        if (intent.action == "${context.packageName}.DEBUG_PROBE") {
            val pending = goAsync()
            Thread({
                try {
                    val started = android.os.SystemClock.elapsedRealtime()
                    val connected = ClawAccessibilityService.isRunning()
                    val size = if (connected) ClawAccessibilityService.getInstance()?.probeOwnWindow() ?: -1 else -1
                    File(context.filesDir, "accessibility-probe.json").writeText(JSONObject().apply {
                        put("connected", connected); put("sampledOwnWindow", size >= 0)
                        put("snapshotChars", size.coerceAtLeast(0)); put("pid", Process.myPid())
                        put("durationMs", android.os.SystemClock.elapsedRealtime() - started)
                        put("updatedAt", System.currentTimeMillis())
                    }.toString())
                } finally { pending.finish() }
            }, "accessibility-probe").start()
            return
        }
        if (intent.action != "${context.packageName}.DEBUG_RESTART") return
        // Models process loss without force-stop, which explicitly disables service restarts.
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 300)
    }
}
