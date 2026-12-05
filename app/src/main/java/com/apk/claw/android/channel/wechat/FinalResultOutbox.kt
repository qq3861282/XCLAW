package com.apk.claw.android.channel.wechat

import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object WeChatFinalResults {
    val instance by lazy { FinalResultOutbox(File(com.apk.claw.android.ClawApplication.instance.filesDir, "task-final-outbox.json")) }
}

/** Durable final results only. API acceptance is recorded separately from client delivery. */
class FinalResultOutbox(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    data class Entry(val id: String, val account: String, val user: String, val text: String,
        val createdAt: Long, var attempts: Int = 0, var nextAttemptAt: Long = 0, var waitForInbound: Boolean = false, @Transient var lease: String = "")
    private val gson = Gson()
    private val entries = if (file.exists()) gson.fromJson(file.readText(), Array<Entry>::class.java).toMutableList() else mutableListOf()
    private val inFlight = mutableMapOf<String, String>()
    @Synchronized fun enqueue(account: String, user: String, task: String, text: String) {
        val id = WeChatRoutes.digest("$account:$user:$task:$text")
        if (entries.none { it.id == id }) { entries.add(Entry(id, account, user, text, clock())); persist() }
    }
    @Synchronized fun claim(account: String, user: String? = null, freshInbound: Boolean = false): List<Entry> {
        if (freshInbound && user != null) entries.filter { it.account == account && it.user == user }.forEach {
            it.waitForInbound = false; it.nextAttemptAt = 0
        }
        val selected = entries.filter { it.account == account && (user == null || it.user == user) &&
            !it.waitForInbound && it.nextAttemptAt <= clock() && it.id !in inFlight }.take(3)
        return selected.map { it.copy(lease = java.util.UUID.randomUUID().toString()).also { claimed -> inFlight[it.id] = claimed.lease } }
    }
    @Synchronized fun accepted(entry: Entry) { if (inFlight[entry.id] != entry.lease) return; entries.removeAll { it.id == entry.id }; inFlight.remove(entry.id); persist() }
    @Synchronized fun failed(entry: Entry, waitForInbound: Boolean) {
        val id = entry.id
        if (inFlight[id] != entry.lease) return
        entries.firstOrNull { it.id == id }?.let {
            it.attempts++; it.waitForInbound = waitForInbound
            it.nextAttemptAt = clock() + (30_000L * (1L shl it.attempts.coerceAtMost(5))).coerceAtMost(900_000)
        }
        inFlight.remove(id); persist()
    }
    @Synchronized fun release(account: String) { entries.filter { it.account == account }.forEach { inFlight.remove(it.id) } }
    @Synchronized fun pending(account: String) = entries.count { it.account == account }
    private fun persist() {
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp")
        java.io.FileOutputStream(temporary).use { it.write(gson.toJson(entries).toByteArray()); it.fd.sync() }
        try { Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING) }
    }
}
