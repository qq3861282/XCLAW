package com.apk.claw.android.agent.runtime

import com.apk.claw.android.agent.LlmProvider
import org.junit.Assert.*
import org.junit.Test

class ProviderCatalogTest {
    @Test fun customGatewaysAndLookalikeDomainsNeverBecomeOfficialVendors() {
        for (url in listOf("https://api.example.com/v1", "https://api.deepseek.com.evil.test", "https://api.minimax.cn@evil.test", "http://api.minimax.cn", "https://api.kimi.com/other", "https://api.deepseek.com:444"))
            assertEquals(url, ModelVendor.CUSTOM, ProviderCatalog.detect(url))
        assertEquals(ModelVendor.MINIMAX, ProviderCatalog.detect("https://api.minimax.cn/anthropic"))
        assertEquals(ModelVendor.DEEPSEEK, ProviderCatalog.detect("https://api.deepseek.com/anthropic"))
        assertEquals(ModelVendor.KIMI_CODE, ProviderCatalog.detect("https://api.kimi.com/coding/"))
    }
    @Test fun officialCliAndDirectApiPathsUseTheirRequiredPrefixes() {
        val expected = mapOf(ModelVendor.MINIMAX to "https://api.minimax.cn/anthropic/v1/messages",
            ModelVendor.DEEPSEEK to "https://api.deepseek.com/anthropic/v1/messages",
            ModelVendor.KIMI_CODE to "https://api.kimi.com/coding/v1/messages")
        for ((vendor, endpoint) in expected) {
            val profile = ProviderCatalog.defaults(vendor, "PHONE_CLI")
            assertEquals(endpoint, ProviderCatalog.route(profile.baseUrl, profile.protocol))
            assertEquals("", profile.apiKey); assertEquals("", profile.model)
        }
        assertEquals("https://api.minimax.cn/v1/chat/completions", ProviderCatalog.defaults(ModelVendor.MINIMAX, "NATIVE").let { ProviderCatalog.route(it.baseUrl, it.protocol) })
        assertEquals("https://api.deepseek.com/chat/completions", ProviderCatalog.defaults(ModelVendor.DEEPSEEK, "NATIVE").let { ProviderCatalog.route(it.baseUrl, it.protocol) })
        assertEquals("https://custom.test/v1/messages", ProviderCatalog.route("https://custom.test/v1/", LlmProvider.ANTHROPIC))
    }
    @Test fun changingCredentialOriginClearsTheKeyButChangingAPathDoesNot() {
        val profile = ProviderCatalog.defaults(ModelVendor.CUSTOM, "PHONE_CLI").copy(baseUrl = "https://gateway.test/v1", apiKey = "synthetic")
        assertEquals("synthetic", ProviderCatalog.editEndpoint(profile, "https://gateway.test:443/anthropic").apiKey)
        assertEquals("", ProviderCatalog.editEndpoint(profile, "https://other.test/v1").apiKey)
        assertEquals("", ProviderCatalog.editEndpoint(profile, "https://gateway.test:444/v1").apiKey)
        assertNull(ProviderCatalog.origin("https://gateway.test/v1?key=secret"))
        assertNull(ProviderCatalog.origin("https://user:pass@gateway.test/v1"))
    }
    @Test fun credentialsAreScopedToVendorAndRuntime() {
        val slots = ModelVendor.entries.flatMap { vendor -> listOf("NATIVE", "PHONE_CLI").map { ProviderCatalog.slot(vendor, it) } }
        assertEquals(10, slots.toSet().size)
        assertTrue(ProviderCatalog.models(ModelVendor.CUSTOM).isEmpty())
    }
}
