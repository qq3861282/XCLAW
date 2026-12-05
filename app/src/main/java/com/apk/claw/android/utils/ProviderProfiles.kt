package com.apk.claw.android.utils

import com.apk.claw.android.agent.LlmProvider
import com.apk.claw.android.agent.runtime.*
import com.google.gson.Gson

/** Keys in provider profiles are encrypted, just like the active credential. */
object ProviderProfiles {
    private data class Stored(val baseUrl: String, val model: String, val protocol: String, val sealedKey: String)
    private fun key(vendor: ModelVendor, backend: String) = "LLM_PROFILE_V1:" + ProviderCatalog.slot(vendor, backend)
    fun has(vendor: ModelVendor, backend: String) = KVUtils.getString(key(vendor, backend)).isNotBlank()
    fun active(): ProviderProfile {
        val base = KVUtils.getLlmBaseUrl()
        val vendor = runCatching { ModelVendor.valueOf(KVUtils.getString("LLM_VENDOR", "")) }.getOrNull()
            ?.takeIf { it == ModelVendor.CUSTOM || it == ProviderCatalog.detect(base) } ?: ProviderCatalog.detect(base)
        val backend = KVUtils.getRuntimeBackend()
        val protocol = if (backend == "PHONE_CLI") LlmProvider.ANTHROPIC else
            runCatching { LlmProvider.valueOf(KVUtils.getLlmProvider()) }.getOrDefault(LlmProvider.OPENAI)
        return ProviderProfile(vendor, backend, base, KVUtils.getLlmModelName(), protocol, KVUtils.getLlmApiKey())
    }
    fun load(vendor: ModelVendor, backend: String): ProviderProfile {
        val saved = KVUtils.getString(key(vendor, backend))
        if (saved.isBlank()) return ProviderCatalog.defaults(vendor, backend)
        return runCatching {
            val value = Gson().fromJson(saved, Stored::class.java)
            ProviderProfile(vendor, backend, value.baseUrl, value.model, LlmProvider.valueOf(value.protocol),
                if (value.sealedKey.isEmpty()) "" else SecureLlmCredentials.decrypt(value.sealedKey))
        }.getOrElse { ProviderCatalog.defaults(vendor, backend) }
    }
    fun save(profile: ProviderProfile) {
        val sealed = if (profile.apiKey.isEmpty()) "" else SecureLlmCredentials.encrypt(profile.apiKey)
        check(KVUtils.putString(key(profile.vendor, profile.backend), Gson().toJson(Stored(profile.baseUrl, profile.model, profile.protocol.name, sealed))))
        KVUtils.sync()
    }
    fun activate(profile: ProviderProfile) {
        require(ProviderCatalog.origin(profile.baseUrl) != null)
        require(profile.vendor == ModelVendor.CUSTOM || profile.vendor == ProviderCatalog.detect(profile.baseUrl))
        require(profile.vendor != ModelVendor.KIMI_CODE || profile.backend == "PHONE_CLI")
        check(KVUtils.setLlmApiKey(profile.apiKey))
        KVUtils.setLlmProvider(profile.protocol.name); KVUtils.setLlmBaseUrl(profile.baseUrl)
        KVUtils.setLlmModelName(profile.model); KVUtils.setRuntimeBackend(profile.backend)
        KVUtils.putString("LLM_VENDOR", profile.vendor.name)
        save(profile)
    }
}
