package io.github.mangi.eta.data.repository

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantMarketplaceRepositoryTest {
    private val bundledCatalog by lazy {
        AssistantMarketplaceRepository.parseAssistantCatalogJson(bundledCatalogFile().readText())
    }

    @Test
    fun parseAssistantCatalogJsonReadsBundledCatalog() {
        val entries = bundledCatalog

        assertEquals(12, entries.size)
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        assertEquals(
            setOf("编程研发", "写作表达", "翻译语言", "效率分析", "学习面试"),
            entries.map { it.category }.toSet(),
        )
        assertEquals(
            setOf(
                "全栈架构师",
                "代码审查专家",
                "学术论文翻译",
                "深度写作润色",
                "技术面试官",
                "产品需求分析师",
                "数据分析与 SQL 专家",
                "英语口语陪练",
                "费曼学习导师",
                "合同条款初审助手",
                "旅行行程规划师",
                "自媒体爆款文案",
            ),
            entries.map { it.name }.toSet(),
        )
        entries.forEach { entry ->
            assertTrue(entry.id, entry.emoji.isNotBlank())
            assertTrue(entry.id, entry.description.isNotBlank())
            assertTrue(entry.id, entry.systemPrompt.isNotBlank())
            assertTrue(entry.id, entry.greeting.isNotBlank())
            assertTrue(entry.id, entry.tags.isNotEmpty())
            assertTrue(entry.id, entry.tags.none { it.isBlank() })
        }
    }

    @Test
    fun parseAssistantCatalogJsonAcceptsMinimalEntryAndDefaultsTags() {
        val raw = """
            [
              {
                "id": "minimal",
                "name": "最小助手",
                "emoji": "🤖",
                "category": "效率分析",
                "description": "只有必填字段",
                "system_prompt": "你是最小助手。",
                "greeting": "你好。"
              }
            ]
        """.trimIndent()

        val entry = AssistantMarketplaceRepository.parseAssistantCatalogJson(raw).single()

        assertEquals("minimal", entry.id)
        assertEquals("你是最小助手。", entry.systemPrompt)
        assertEquals(emptyList<String>(), entry.tags)
    }

    @Test
    fun parseAssistantCatalogJsonRejectsMalformedOrIncompleteCatalog() {
        assertThrows(IllegalArgumentException::class.java) {
            AssistantMarketplaceRepository.parseAssistantCatalogJson("")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AssistantMarketplaceRepository.parseAssistantCatalogJson("{}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AssistantMarketplaceRepository.parseAssistantCatalogJson("""[{"id":"only-id"}]""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AssistantMarketplaceRepository.parseAssistantCatalogJson(
                """
                    [
                      {"id":"dup","name":"甲","emoji":"🤖","category":"效率分析","description":"","system_prompt":"x","greeting":""},
                      {"id":"dup","name":"乙","emoji":"🤖","category":"效率分析","description":"","system_prompt":"x","greeting":""}
                    ]
                """.trimIndent(),
            )
        }
    }

    @Test
    fun filterAssistantCatalogMatchesCategoryIncludingAllLabel() {
        val entries = bundledCatalog

        assertEquals(
            listOf("writing-polisher", "viral-copywriter"),
            AssistantMarketplaceRepository.filterAssistantCatalog(entries, "写作表达", "").map { it.id },
        )
        assertEquals(
            entries.map { it.id },
            AssistantMarketplaceRepository.filterAssistantCatalog(entries, "全部", "").map { it.id },
        )
        assertEquals(
            entries.map { it.id },
            AssistantMarketplaceRepository.filterAssistantCatalog(entries, null, "").map { it.id },
        )
        assertEquals(
            listOf("paper-translator", "english-speaking-coach"),
            AssistantMarketplaceRepository.filterAssistantCatalog(entries, "翻译语言", "  ").map { it.id },
        )
    }

    @Test
    fun filterAssistantCatalogMatchesChineseAndEnglishKeywords() {
        val entries = bundledCatalog

        assertEquals(
            listOf("fullstack-architect"),
            AssistantMarketplaceRepository.filterAssistantCatalog(entries, null, "架构").map { it.id },
        )
        assertEquals(
            listOf("data-sql-analyst"),
            AssistantMarketplaceRepository.filterAssistantCatalog(entries, null, "sql").map { it.id },
        )
        // 仅命中英文标签：Kubernetes 出现在全栈架构师的 tags 里。
        assertEquals(
            listOf("fullstack-architect"),
            AssistantMarketplaceRepository.filterAssistantCatalog(entries, null, "kubernetes").map { it.id },
        )
        assertEquals(
            listOf("feynman-tutor"),
            AssistantMarketplaceRepository.filterAssistantCatalog(entries, "学习面试", "费曼").map { it.id },
        )
        assertTrue(
            AssistantMarketplaceRepository.filterAssistantCatalog(entries, null, "不存在的关键词").isEmpty(),
        )
    }

    @Test
    fun encodeAssistantShareJsonRoundTripsAllFields() {
        val entry = AssistantCatalogEntry(
            id = "share-round-trip",
            name = "测试助手",
            emoji = "🧪",
            category = "效率分析",
            description = "用于验证分享 JSON 的往返。",
            systemPrompt = "你是测试助手。\n请先复述问题，再分步骤回答。",
            greeting = "你好，我是测试助手。",
            tags = listOf("测试", "JSON", "重试"),
        )

        val encoded = AssistantMarketplaceRepository.encodeAssistantShareJson(entry)

        assertTrue(encoded.contains("\"system_prompt\""))
        assertEquals(entry, AssistantMarketplaceRepository.decodeAssistantShareJson(encoded))
    }

    @Test
    fun decodeAssistantShareJsonToleratesInvalidPayloads() {
        val invalidPayloads = listOf(
            "",
            "   ",
            "not json at all",
            "{}",
            """{"id":"x"}""",
            """[1,2]""",
            """[{}]""",
            """{"id":"","name":"空 id","emoji":"🤖","category":"效率分析","description":"","system_prompt":"x","greeting":""}""",
            """{"id":"x","name":"缺字段","emoji":"🤖","category":"效率分析","description":"","greeting":""}""",
        )

        invalidPayloads.forEach { raw ->
            assertNull("应当拒绝：$raw", AssistantMarketplaceRepository.decodeAssistantShareJson(raw))
        }
    }

    @Test
    fun decodeAssistantShareJsonAcceptsSingleEntryArrayAndUnknownFields() {
        val raw = """
            [
              {
                "id": "pasted",
                "name": "粘贴助手",
                "emoji": "📋",
                "category": "效率分析",
                "description": "从数组粘贴",
                "system_prompt": "你是粘贴助手。",
                "greeting": "你好。",
                "tags": ["粘贴"],
                "unknown_field": 42
              }
            ]
        """.trimIndent()

        val entry = AssistantMarketplaceRepository.decodeAssistantShareJson(raw)

        assertNotNull(entry)
        assertEquals("pasted", entry?.id)
        assertEquals(listOf("粘贴"), entry?.tags)
    }

    private fun bundledCatalogFile(): File {
        val workingDirectory = File(requireNotNull(System.getProperty("user.dir")))
        val assetsRoot = listOf(
            File(workingDirectory, "app/src/main/assets"),
            File(workingDirectory, "src/main/assets"),
        ).firstOrNull { it.isDirectory } ?: error("找不到 assets 目录")
        return File(assetsRoot, "assistants/catalog.json")
    }
}
