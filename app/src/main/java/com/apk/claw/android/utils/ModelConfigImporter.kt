package com.apk.claw.android.utils

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URI

/** One-time private provisioning; the credential is never an APK resource or log message. */
object ModelConfigImporter {
    fun consume(context: Context) {
        val file = File(context.filesDir, "pending-model-config.json")
        if (!file.isFile) return
        try {
            require(file.length() in 1..16384)
            val json = JSONObject(file.readText())
            val base = json.getString("baseUrl").trimEnd('/')
            val uri = URI(base)
            require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null)
            val model = json.getString("modelName").trim()
            val key = json.getString("apiKey").trim()
            val provider = json.getString("provider")
            require(model.isNotBlank() && key.isNotBlank() && provider in setOf("OPENAI", "ANTHROPIC"))
            check(KVUtils.setLlmApiKey(key))
            KVUtils.setLlmProvider(provider); KVUtils.setLlmBaseUrl(base); KVUtils.setLlmModelName(model)
            if (json.has("runtimeBackend")) KVUtils.setRuntimeBackend(json.getString("runtimeBackend"))
            KVUtils.sync()
        } finally { file.delete() }
    }
}
