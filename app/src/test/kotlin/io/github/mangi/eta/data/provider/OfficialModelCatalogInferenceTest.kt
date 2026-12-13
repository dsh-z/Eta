package io.github.mangi.eta.data.provider

import io.github.mangi.eta.data.model.CustomProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.model.ReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialModelCatalogInferenceTest {

    @Test
    fun enrichesCustomProxyModelsWithPrefixSuffixAndHyphenVariants() {
        val customProxy = CustomProviderSetting(
            id = "custom-proxy",
            name = "大肥鱼",
            baseUrl = "https://proxy.example.com/v1",
        )
        val rawModels = listOf(
            Model(
                id = "m1",
                modelId = "workbuddy-ai/hy4flash-free",
                displayName = "workbuddy-ai/hy4flash-free",
                source = ModelSource.REMOTE,
            ),
            Model(
                id = "m2",
                modelId = "anthropic/claude-sonnet-4-5-thinking",
                displayName = "anthropic/claude-sonnet-4-5-thinking",
                source = ModelSource.REMOTE,
            ),
            Model(
                id = "m3",
                modelId = "openai/gpt-5.4:free",
                displayName = "openai/gpt-5.4:free",
                source = ModelSource.REMOTE,
            ),
            Model(
                id = "m4",
                modelId = "deepseek/deepseek-r1-20250528",
                displayName = "deepseek/deepseek-r1-20250528",
                source = ModelSource.REMOTE,
            ),
        )

        val enriched = OfficialModelCatalog.enrich(customProxy, rawModels).associateBy { it.modelId }

        val hy4 = enriched.getValue("workbuddy-ai/hy4flash-free")
        assertEquals("workbuddy-ai/hy4flash-free", hy4.displayName)
        assertEquals(1_000_000, hy4.contextWindow)
        assertTrue(hy4.supportsReasoning)
        assertNotNull(hy4.reasoningCapabilities)

        val claude = enriched.getValue("anthropic/claude-sonnet-4-5-thinking")
        assertEquals(200_000, claude.contextWindow)
        assertTrue(claude.supportsReasoning)
        assertTrue(ReasoningEffort.HIGH in claude.reasoningCapabilities!!.supportedEfforts)

        val gpt5 = enriched.getValue("openai/gpt-5.4:free")
        assertEquals(400_000, gpt5.contextWindow)
        assertTrue(gpt5.supportsReasoning)

        val r1 = enriched.getValue("deepseek/deepseek-r1-20250528")
        assertEquals(128_000, r1.contextWindow)
        assertTrue(r1.supportsReasoning)
        assertFalse(r1.reasoningCapabilities!!.canDisable)
    }

    @Test
    fun respectsExplicitRemoteDisableEvenWhenModelMatchesCatalog() {
        val customProxy = CustomProviderSetting(
            id = "custom-proxy",
            name = "Custom",
            baseUrl = "https://proxy.example.com/v1",
        )
        val raw = Model(
            id = "m1",
            modelId = "workbuddy-ai/hy4flash-free",
            displayName = "workbuddy-ai/hy4flash-free",
            contextWindow = 64_000,
            reasoning = false,
            source = ModelSource.REMOTE,
        )
        val enriched = OfficialModelCatalog.enrich(customProxy, listOf(raw)).single()
        assertEquals(64_000, enriched.contextWindow)
        assertFalse(enriched.supportsReasoning)
    }
}
