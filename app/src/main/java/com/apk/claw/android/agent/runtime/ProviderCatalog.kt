package com.apk.claw.android.agent.runtime

import com.apk.claw.android.agent.LlmProvider
import java.net.URI

/** A vendor is separate from the wire protocol. Unknown gateways always remain custom. */
enum class ModelVendor { CUSTOM, ANTHROPIC, MINIMAX, DEEPSEEK, KIMI_CODE }

data class ProviderProfile(val vendor: ModelVendor, val backend: String, val baseUrl: String,
    val model: String, val protocol: LlmProvider, val apiKey: String = "")

object ProviderCatalog {
    fun origin(base: String): String? = runCatching {
        val uri = URI(base.trim())
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) null
        else "https://${uri.host.lowercase()}" + if (uri.port != -1 && uri.port != 443) ":${uri.port}" else ""
    }.getOrNull()

    fun detect(base: String): ModelVendor {
        val uri = runCatching { URI(base.trim()) }.getOrNull() ?: return ModelVendor.CUSTOM
        if (origin(base) == null || (uri.port != -1 && uri.port != 443)) return ModelVendor.CUSTOM
        return when (uri.host?.lowercase()) {
            "api.anthropic.com" -> ModelVendor.ANTHROPIC
            "api.deepseek.com" -> ModelVendor.DEEPSEEK
            "api.minimax.cn", "api.minimaxi.com", "api.minimax.io" -> ModelVendor.MINIMAX
            "api.kimi.com", "api.kimi.ai" -> if (uri.path == "/coding" || uri.path.startsWith("/coding/")) ModelVendor.KIMI_CODE else ModelVendor.CUSTOM
            else -> ModelVendor.CUSTOM
        }
    }

    fun defaults(vendor: ModelVendor, backend: String): ProviderProfile {
        val cli = backend == "PHONE_CLI"
        val protocol = if (cli || vendor == ModelVendor.ANTHROPIC || vendor == ModelVendor.KIMI_CODE) LlmProvider.ANTHROPIC else LlmProvider.OPENAI
        val base = when (vendor) {
            ModelVendor.CUSTOM -> ""
            ModelVendor.ANTHROPIC -> "https://api.anthropic.com"
            ModelVendor.MINIMAX -> if (cli) "https://api.minimax.cn/anthropic" else "https://api.minimax.cn/v1"
            ModelVendor.DEEPSEEK -> if (cli) "https://api.deepseek.com/anthropic" else "https://api.deepseek.com"
            ModelVendor.KIMI_CODE -> "https://api.kimi.com/coding"
        }
        return ProviderProfile(vendor, backend, base, "", protocol)
    }

    fun models(vendor: ModelVendor, backend: String = "PHONE_CLI") = when (vendor) {
        ModelVendor.MINIMAX -> listOf("MiniMax-M3.1-Flash", "MiniMax-M3") + if (backend == "NATIVE") listOf("MiniMax-M2.7") else emptyList()
        ModelVendor.DEEPSEEK -> listOf("deepseek-flash", "deepseek-v4-pro")
        ModelVendor.KIMI_CODE -> listOf("kimi-for-coding", "k3.1-pro", "k3.1-pro-highspeed", "k3", "k3-256k", "kimi-for-coding-highspeed")
        else -> emptyList()
    }

    fun route(base: String, protocol: LlmProvider, models: Boolean = false): String {
        val root = base.trim().trimEnd('/')
        return if (protocol == LlmProvider.ANTHROPIC) root.removeSuffix("/v1") + if (models) "/v1/models" else "/v1/messages"
        else root + if (models) "/models" else "/chat/completions"
    }

    fun slot(vendor: ModelVendor, backend: String) = "${vendor.name}:$backend"

    /** An endpoint edit cannot silently move a saved credential to another origin. */
    fun editEndpoint(profile: ProviderProfile, address: String): ProviderProfile {
        val old = origin(profile.baseUrl); val next = origin(address)
        return profile.copy(baseUrl = address, apiKey = if (old != null && next != old) "" else profile.apiKey)
    }
}
