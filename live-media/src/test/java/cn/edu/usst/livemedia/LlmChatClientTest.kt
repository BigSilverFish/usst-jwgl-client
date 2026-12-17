package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.asr.AsrSettingsStore
import cn.edu.usst.livemedia.llm.LlmChatClient
import cn.edu.usst.livemedia.llm.LlmMessage
import cn.edu.usst.livemedia.model.LlmProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmChatClientTest {

    @Test
    fun deriveModelsEndpointAndPrioritizeModelsWorkCleanly() {
        assertEquals("usst-ai-webui", AsrSettingsStore.LLM_PRESETS[0].id)
        assertEquals(
            "https://ai.usst.edu.cn/api/models",
            LlmChatClient.deriveModelsEndpoint("https://ai.usst.edu.cn/api")
        )
        assertEquals(
            "https://aiapi.usst.edu.cn/v1/models",
            LlmChatClient.deriveModelsEndpoint("https://aiapi.usst.edu.cn/v1/chat/completions")
        )

        val json = """
            {"data":[{"id":"Qwen2.5-7B-Instruct"},{"id":"glm-4.6"},{"id":"DeepSeek-V4-Pro"},{"id":"DeepSeek-V4-Flash"},{"id":"DeepSeek-V4-Flash"}]}
        """.trimIndent()
        assertEquals(
            listOf("DeepSeek-V4-Flash", "DeepSeek-V4-Pro", "glm-4.6", "Qwen2.5-7B-Instruct"),
            LlmChatClient.parseModelsResponse(json)
        )
        assertEquals("DeepSeek-V4-Pro", LlmChatClient.USST_DEFAULT_MODEL_ID)
        assertEquals("DeepSeek-V4-Pro", AsrSettingsStore.LLM_PRESETS[0].model)
        assertEquals(
            listOf("DeepSeek-V4-Flash", "DeepSeek-V4-Pro", "glm-4.6"),
            LlmChatClient.filterSelectableModels(
                listOf("Qwen2.5-7B-Instruct", "glm-4.6", "DeepSeek-V4-Pro", "DeepSeek-V4-Flash"),
                "https://ai.usst.edu.cn/api/chat/completions",
                includeHiddenUsstModels = false
            )
        )
        assertEquals(
            1,
            LlmChatClient.countHiddenUsstModels(
                listOf("Qwen2.5-7B-Instruct", "glm-4.6", "DeepSeek-V4-Pro", "DeepSeek-V4-Flash"),
                "https://ai.usst.edu.cn/api/chat/completions"
            )
        )
        assertEquals(
            listOf("DeepSeek-V4-Flash", "DeepSeek-V4-Pro", "glm-4.6", "Qwen2.5-7B-Instruct"),
            LlmChatClient.filterSelectableModels(
                listOf("Qwen2.5-7B-Instruct", "glm-4.6", "DeepSeek-V4-Pro", "DeepSeek-V4-Flash"),
                "https://ai.usst.edu.cn/api/chat/completions",
                includeHiddenUsstModels = true
            )
        )
        assertEquals(
            listOf("DeepSeek-V4-Flash", "DeepSeek-V4-Pro", "glm-4.6", "Qwen2.5-7B-Instruct"),
            LlmChatClient.filterSelectableModels(
                listOf("Qwen2.5-7B-Instruct", "glm-4.6", "DeepSeek-V4-Pro", "DeepSeek-V4-Flash"),
                "https://api.openai.com/v1/chat/completions"
            )
        )
        assertEquals("DeepSeek-V4-Flash", LlmChatClient.displayModelName("DeepSeek-V4-Flash"))
        assertEquals("DeepSeek-V4-Pro", LlmChatClient.displayModelName("DeepSeek-V4-Pro"))
        assertEquals("glm-4.6", LlmChatClient.displayModelName("glm-4.6"))
        assertEquals("DeepSeek-V4-Flash" to null, LlmChatClient.modelChipParts("DeepSeek-V4-Flash"))
        assertEquals("glm-4.6" to null, LlmChatClient.modelChipParts("glm-4.6"))
        assertEquals("gpt-4o", LlmChatClient.displayModelName("gpt-4o"))
        assertEquals("sk-abc...wxyz", LlmChatClient.maskApiKey("sk-abcdef1234567890wxyz"))
    }

    @Test
    fun llmProfilesSerializeAndParseRoundTrip() {
        val profiles = listOf(
            LlmProfile(
                id = "p_usst",
                name = "上理免费渠道",
                presetId = "usst-ai-webui",
                endpoint = "https://ai.usst.edu.cn/api/chat/completions",
                model = "DeepSeek-V4-Pro",
                apiKey = "sk-usst",
                cachedModels = listOf("DeepSeek-V4-Flash", "DeepSeek-V4-Pro", "glm-4.6", "Qwen3-30B-A3B")
            ),
            LlmProfile(
                id = "p_relay",
                name = "中转站渠道",
                presetId = "custom-relay",
                endpoint = "https://relay.example.com/v1/chat/completions",
                model = "claude-3-7-sonnet",
                apiKey = "sk-relay",
                cachedModels = listOf("claude-3-7-sonnet", "gpt-4o")
            )
        )
        val parsed = AsrSettingsStore.parseLlmProfiles(AsrSettingsStore.serializeLlmProfiles(profiles))
        assertEquals(2, parsed.size)
        assertEquals("DeepSeek-V4-Pro", parsed[0].model)
        assertEquals(4, parsed[0].cachedModels.size)
        assertEquals("中转站渠道", parsed[1].name)
        assertEquals("DeepSeek 官方", AsrSettingsStore.defaultProfileName("deepseek", "https://api.deepseek.com/v1/chat/completions"))
        assertEquals("中转站渠道", AsrSettingsStore.defaultProfileName("custom-relay", "https://relay.example.com/v1/chat/completions"))
    }

    @Test
    fun visionModelRoutingAndMultimodalMessagesWorkCleanly() {
        assertTrue(LlmChatClient.isVisionModel("DeepSeek-V4-Flash"))
        assertTrue(LlmChatClient.isVisionModel("DeepSeek-V4-Pro"))
        assertTrue(LlmChatClient.isVisionModel("glm-4.6"))
        assertFalse(LlmChatClient.isVisionModel("DeepSeek-R1"))
        assertTrue(LlmChatClient.isVisionModel("Qwen3-VL-30B-A3B-Instruct"))
        assertTrue(LlmChatClient.isVisionModel("gpt-4o-mini"))

        assertEquals(
            "DeepSeek-V4-Pro",
            LlmChatClient.pickVisionModel("DeepSeek-V4-Pro", "https://ai.usst.edu.cn/api/chat/completions")
        )
        assertEquals(
            "DeepSeek-V4-Flash",
            LlmChatClient.pickVisionModel("DeepSeek-V4-Flash", "https://ai.usst.edu.cn/api/chat/completions")
        )
        assertEquals(
            "glm-4.6",
            LlmChatClient.pickVisionModel("glm-4.6", "https://ai.usst.edu.cn/api/chat/completions")
        )
        assertEquals(
            "DeepSeek-V4-Pro",
            LlmChatClient.pickVisionModel("DeepSeek-R1", "https://ai.usst.edu.cn/api/chat/completions")
        )
        assertEquals(
            "Qwen2.5-VL-72B-Instruct",
            LlmChatClient.pickVisionModel("Qwen2.5-VL-72B-Instruct", "https://ai.usst.edu.cn/api/chat/completions")
        )
        assertEquals(
            "custom-local-model",
            LlmChatClient.pickVisionModel("custom-local-model", "http://127.0.0.1:11434/v1/chat/completions")
        )

        val arr = LlmChatClient.buildMessagesJson(
            listOf(
                LlmMessage("system", "sys"),
                LlmMessage("user", "solve this", listOf("data:image/jpeg;base64,AAA="))
            )
        )
        assertEquals(2, arr.length())
        assertEquals("sys", arr.getJSONObject(0).getString("content"))
        val parts = arr.getJSONObject(1).getJSONArray("content")
        assertEquals(2, parts.length())
        assertEquals("text", parts.getJSONObject(0).getString("type"))
        assertEquals("image_url", parts.getJSONObject(1).getString("type"))
        assertEquals(
            "data:image/jpeg;base64,AAA=",
            parts.getJSONObject(1).getJSONObject("image_url").getString("url")
        )
    }
}
