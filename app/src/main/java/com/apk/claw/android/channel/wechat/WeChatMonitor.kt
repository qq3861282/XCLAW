package com.apk.claw.android.channel.wechat

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

data class WeChatHealth(val state: String, val lastPollAt: Long = 0, val failures: Int = 0,
    val lastError: String = "", val polls: Long = 0)

/** One cancellable worker owns one cursor. A retired worker cannot dispatch or checkpoint. */
class WeChatMonitor(
    private val account: String,
    initialCursor: String,
    private val fetch: (String, Long) -> GetUpdatesResp?,
    private val cancelFetch: () -> Unit,
    private val deliver: (WeChatMessage, String) -> Unit,
    private val checkpoint: (String) -> Unit,
    private val healthChanged: (WeChatHealth) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val startup: () -> Unit = {}
) : Closeable {
    private val active = AtomicBoolean(false)
    private val ownership = Any()
    private var cursor = initialCursor
    @Volatile private var thread: Thread? = null
    @Volatile var health = WeChatHealth("STOPPED"); private set
    fun connected() = active.get() && thread?.isAlive == true && health.state == "CONNECTED" && clock() - health.lastPollAt < 180_000
    fun running() = active.get() && thread?.isAlive == true
    fun start() {
        check(active.compareAndSet(false, true))
        thread = Thread({ run() }, "wechat-monitor").apply { isDaemon = true }
        thread!!.start()
    }
    private fun state(name: String, error: String = "", failure: Int = 0, success: Boolean = false) {
        health = WeChatHealth(name, if (success) clock() else health.lastPollAt, failure, error, health.polls + if (success) 1 else 0)
        healthChanged(health)
    }
    private fun run() {
        var failures = 0; var timeout = 35_000L
        try {
            state("CONNECTING")
            var announce = true
            var nextAnnouncement = 0L
            while (active.get() && !Thread.currentThread().isInterrupted) {
                try {
                    if (WeChatApiClient.isSessionPaused(account)) {
                        state("AUTH_REQUIRED", "credential rejected; login required")
                        sleep(WeChatApiClient.getRemainingPauseMs(account).coerceIn(1, 30_000)); continue
                    }
                    if (announce && clock() >= nextAnnouncement) {
                        nextAnnouncement = clock() + 60_000
                        try { startup(); announce = false }
                        catch (e: Exception) {
                            if (e is InterruptedException) throw e
                            if (e is WeChatApiException && e.authenticationRequired) throw e
                            state("CONNECTING", "client-start notification failed: ${e.javaClass.simpleName}")
                        }
                    }
                    val response = fetch(cursor, timeout) ?: throw java.io.IOException("empty or invalid response")
                    if (!active.get()) break
                    if ((response.ret ?: 0) != 0 || (response.errcode ?: 0) != 0)
                        throw WeChatApiException(ret = response.ret ?: 0, code = response.errcode ?: 0)
                    timeout = (response.longpollingTimeoutMs ?: timeout).coerceIn(5_000, 120_000)
                    synchronized(ownership) {
                        if (!active.get()) return
                        response.msgs.orEmpty().forEachIndexed { i, msg ->
                            if (!active.get()) return
                            deliver(msg, "$cursor:$i")
                        }
                        if (!active.get()) return
                        response.getUpdatesBuf?.takeIf { it.isNotBlank() && it != cursor }?.let { checkpoint(it); cursor = it }
                        failures = 0; state("CONNECTED", success = true)
                    }
                    // A misconfigured endpoint must not create a tight request loop.
                    sleep(100)
                } catch (_: InterruptedException) { break }
                catch (e: Exception) {
                    if (!active.get()) break
                    if (e is WeChatApiException && e.authenticationRequired) {
                        WeChatApiClient.pauseSession(account)
                        state("AUTH_REQUIRED", e.message.orEmpty())
                    } else {
                        announce = true
                        failures++; state("RECONNECTING", if (e is WeChatApiException) e.message.orEmpty() else e.javaClass.simpleName, failures)
                        sleep(if (failures >= 3) 30_000 else 2_000)
                    }
                }
            }
        } catch (_: InterruptedException) { }
        finally { active.set(false); state("STOPPED", health.lastError) }
    }
    override fun close() {
        active.set(false); cancelFetch(); thread?.interrupt()
        // Wait for any in-progress dispatch before publishing a replacement worker.
        synchronized(ownership) { }
        if (Thread.currentThread() != thread) thread?.join(2000)
    }
}
