package com.apk.claw.android.agent.runtime

import com.apk.claw.android.agent.AgentConfig
import com.apk.claw.android.agent.LlmProvider
import com.google.gson.JsonParser
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ModelGatewayTest {
    @Test fun reasoningIsPreservedBetweenAnOpenAiToolCallAndItsReceipt() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"reasoning_content":"synthetic reasoning","reasoning_details":[{"type":"reasoning.text","text":"details"}],"tool_calls":[{"id":"original","type":"function","function":{"name":"get_screen_info","arguments":"{}"}}]}}]}"""))
            server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"content":"OK"}}]}"""))
            ModelGateway(config(server, LlmProvider.OPENAI)).use { gateway ->
                gateway.decide(observation); server.takeRequest()
                gateway.decide(observation.copy(previousTool = ExecutedToolReceipt("get_screen_info", emptyMap(), "real screen result", false)))
                val messages = JsonParser.parseString(server.takeRequest().body.readUtf8()).asJsonObject.getAsJsonArray("messages")
                val assistant = messages.first { it.asJsonObject.get("role").asString == "assistant" }.asJsonObject
                assertEquals("synthetic reasoning", assistant.get("reasoning_content").asString)
                assertEquals("details", assistant.getAsJsonArray("reasoning_details")[0].asJsonObject.get("text").asString)
                assertTrue(assistant.get("content").isJsonNull)
                assertEquals("real screen result", messages.first { it.asJsonObject.get("role").asString == "tool" }.asJsonObject.get("content").asString)
            }
        }
    }
    @Test fun anthropicThinkingAndItsSignatureSurviveToolFeedback() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"stop_reason":"tool_use","content":[{"type":"thinking","thinking":"synthetic reasoning","signature":"signed-block"},{"type":"text","text":"observe"},{"type":"tool_use","id":"original","name":"get_screen_info","input":{}}]}"""))
            server.enqueue(MockResponse().setBody("""{"stop_reason":"end_turn","content":[{"type":"text","text":"OK"}]}"""))
            ModelGateway(config(server, LlmProvider.ANTHROPIC).copy(baseUrl = server.url("/anthropic").toString().replace("localhost", "127.0.0.1"))).use { gateway ->
                gateway.decide(observation)
                assertEquals("/anthropic/v1/messages", server.takeRequest().path)
                gateway.decide(observation.copy(previousTool = ExecutedToolReceipt("get_screen_info", emptyMap(), "verified result", false)))
                val messages = JsonParser.parseString(server.takeRequest().body.readUtf8()).asJsonObject.getAsJsonArray("messages")
                val blocks = messages.first { it.asJsonObject.get("role").asString == "assistant" }.asJsonObject.getAsJsonArray("content")
                assertEquals(3, blocks.size())
                assertEquals("signed-block", blocks[0].asJsonObject.get("signature").asString)
                assertEquals("synthetic reasoning", blocks[0].asJsonObject.get("thinking").asString)
            }
        }
    }
    @Test fun redirectsCannotMoveACredentialToAnotherEndpoint() {
        MockWebServer().use { first -> MockWebServer().use { other ->
            other.start()
            first.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/collect")))
            ModelGateway(config(first, LlmProvider.OPENAI)).use { gateway ->
                try { gateway.decide(observation); fail("Redirect accepted") } catch (_: java.io.IOException) { }
                assertEquals(1, first.requestCount); assertEquals(0, other.requestCount)
            }
        } }
    }
    private val observation = Observation("浏览摄影内容", "Package: com.xingin.xhs", "禁止搜索", "仅供去重，不是待办", emptyList(), null,
        imageBase64 = "iVBORw0KGgo=", lastToolObservation = "Historical task outcome: completed")
    private fun config(server: MockWebServer, provider: LlmProvider) = AgentConfig(
        apiKey = "synthetic-test-key", modelName = "claude-test-model", provider = provider,
        baseUrl = server.url(if (provider == LlmProvider.ANTHROPIC) "/" else "/v1").toString().replace("localhost", "127.0.0.1")
    )
    @Test fun nativeClaudeReceivesActualImageAndParsesOneTool() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"stop_reason":"tool_use","content":[{"type":"tool_use","name":"tap","input":{"x":100,"y":200}}],"usage":{"input_tokens":10,"output_tokens":12,"cache_read_input_tokens":2}}"""))
            ModelGateway(config(server, LlmProvider.ANTHROPIC)).use { gateway ->
                val decision = gateway.decide(observation)
                assertEquals("tap", decision.tool)
                assertEquals(100.0, decision.parameters["x"])
                assertEquals(24, decision.tokens)
                val request = server.takeRequest()
                assertEquals("/v1/messages", request.path)
                assertEquals("synthetic-test-key", request.getHeader("x-api-key"))
                val json = JsonParser.parseString(request.body.readUtf8()).asJsonObject
                val blocks = json.getAsJsonArray("messages")[0].asJsonObject.getAsJsonArray("content")
                assertTrue(blocks.any { it.asJsonObject.get("type").asString == "image" })
                assertFalse(json.has("temperature"))
                assertTrue(json.getAsJsonObject("tool_choice").get("disable_parallel_tool_use").asBoolean)
            }
        }
    }

    @Test fun miniMaxUsesItsExactConfiguredModelAndProtocol() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"tool_calls","message":{"tool_calls":[{"function":{"name":"get_screen_info","arguments":"{}"}}]}}],"usage":{"total_tokens":9}}"""))
            ModelGateway(config(server, LlmProvider.OPENAI).copy(modelName = "MiniMax-M3.1-Flash")).use { gateway ->
                assertEquals("get_screen_info", gateway.decide(observation).tool)
                val request = server.takeRequest()
                assertEquals("/v1/chat/completions", request.path)
                assertEquals("Bearer synthetic-test-key", request.getHeader("Authorization"))
                val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
                assertFalse(body.get("parallel_tool_calls").asBoolean)
                assertEquals("MiniMax-M3.1-Flash", body.get("model").asString)
                assertTrue(body.toString().contains("Historical task outcome: completed"))
            }
        }
    }

    @Test fun multipleOrTruncatedActionsNeverBecomeAnExecutableDecision() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"stop_reason":"tool_use","content":[{"type":"tool_use","name":"tap","input":{}},{"type":"tool_use","name":"tap","input":{}}]}"""))
            server.enqueue(MockResponse().setBody("""{"stop_reason":"max_tokens","content":[]}"""))
            ModelGateway(config(server, LlmProvider.ANTHROPIC)).use { gateway ->
                repeat(2) {
                    try { gateway.decide(observation); fail("Unsafe response was accepted") }
                    catch (_: IllegalArgumentException) { }
                }
            }
        }
    }

    @Test fun cancellationClosesAnInFlightModelCall() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val worker = Executors.newSingleThreadExecutor()
            ModelGateway(config(server, LlmProvider.ANTHROPIC)).use { gateway ->
                val result = worker.submit<Boolean> { try { gateway.decide(observation); false } catch (_: Exception) { true } }
                assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                gateway.cancel()
                assertTrue(result.get(3, TimeUnit.SECONDS))
            }
            worker.shutdownNow()
        }
    }

    @Test fun anEmptyModelNeverSendsAnApiRequest() {
        MockWebServer().use { server ->
            ModelGateway(config(server, LlmProvider.OPENAI).copy(modelName = "")).use { gateway ->
                try { gateway.decide(observation); fail("Empty model was accepted") }
                catch (_: IllegalArgumentException) { }
                assertEquals(0, server.requestCount)
            }
        }
    }

    @Test fun aCompletedToolIsRepresentedAsNativeProtocolHistory() {
        for (provider in LlmProvider.entries) MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(if (provider == LlmProvider.ANTHROPIC)
                """{"stop_reason":"end_turn","content":[{"type":"text","text":"OK"}]}""" else
                """{"choices":[{"finish_reason":"stop","message":{"content":"OK"}}]}"""))
            val actualResult = "Archived outcome " + "x".repeat(2000)
            ModelGateway(config(server, provider)).use { gateway ->
                gateway.decide(observation.copy(previousTool = ExecutedToolReceipt("get_task_history", mapOf("limit" to 3), actualResult, false)))
                val json = JsonParser.parseString(server.takeRequest().body.readUtf8()).asJsonObject
                val messages = json.getAsJsonArray("messages")
                val assistant = messages.first { it.asJsonObject.get("role").asString == "assistant" }.asJsonObject
                if (provider == LlmProvider.OPENAI) {
                    assertEquals("get_task_history", assistant.getAsJsonArray("tool_calls")[0].asJsonObject.getAsJsonObject("function").get("name").asString)
                    assertEquals(actualResult, messages.first { it.asJsonObject.get("role").asString == "tool" }.asJsonObject.get("content").asString)
                } else {
                    assertEquals("tool_use", assistant.getAsJsonArray("content")[0].asJsonObject.get("type").asString)
                    val result = messages.last().asJsonObject.getAsJsonArray("content")[0].asJsonObject
                    assertEquals("tool_result", result.get("type").asString)
                    assertEquals(actualResult, result.get("content").asString)
                }
            }
        }
    }
}
