package com.apk.claw.android

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.apk.claw.android.utils.KVUtils
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import com.apk.claw.android.agent.AgentConfig
import com.apk.claw.android.agent.LlmProvider
import com.apk.claw.android.agent.runtime.ModelGateway
import com.apk.claw.android.agent.runtime.Observation
import org.junit.Assert.*

/** Contacts only the user's already-configured model host; never prints credentials. */
@RunWith(AndroidJUnit4::class)
class ConfigurationInstrumentedTest {
    @Test fun configuredMiniMaxMakesAHarmlessToolDecision() {
        assertEquals("MiniMax-M3.1-Flash", KVUtils.getLlmModelName())
        assertTrue(KVUtils.hasLlmConfig())
        val config = AgentConfig(apiKey = KVUtils.getLlmApiKey(), baseUrl = KVUtils.getLlmBaseUrl(),
            modelName = KVUtils.getLlmModelName(), provider = LlmProvider.OPENAI,
            systemPrompt = "Harmless protocol test. Do not operate a device. Call finish once with a short summary OK. No other action is needed.")
        ModelGateway(config).use { gateway ->
            val result = gateway.decide(Observation("仅测试模型接入，调用 finish 结束；不操作手机。", "Synthetic test screen; no real screen shared", "", "", emptyList(), null))
            assertEquals("finish", result.tool)
        }
        // Deliberately do not execute the returned tool.
    }

    @Test fun listConfiguredModels() {
        val result = Bundle()
        val base = KVUtils.getLlmBaseUrl().trimEnd('/')
        if (!base.startsWith("https://") || KVUtils.getLlmApiKey().isBlank()) {
            result.putString("model_probe", "configuration_missing")
        } else {
            try {
                val connection = URL("$base/models").openConnection() as HttpURLConnection
                connection.connectTimeout = 12000
                connection.readTimeout = 12000
                connection.setRequestProperty("Authorization", "Bearer ${KVUtils.getLlmApiKey()}")
                try {
                    result.putInt("model_probe_status", connection.responseCode)
                    if (connection.responseCode == 200) {
                        val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                        val models = json.optJSONArray("data")
                        val ids = (0 until (models?.length() ?: 0)).map { models!!.getJSONObject(it).optString("id") }
                        result.putBoolean("configured_model_listed", KVUtils.getLlmModelName() in ids)
                    }
                } finally { connection.disconnect() }
            } catch (e: Exception) { result.putString("model_probe", e.javaClass.simpleName) }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, result)
    }
}
