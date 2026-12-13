package io.github.mangi.eta.data.repository

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepResearchRepositoryTest {

    @Test
    fun parseResearchSubQueriesReadsJsonStringArray() {
        val raw = """
            [
              "量子计算最新进展",
              "quantum computing hardware roadmap",
              "量子纠错的主要挑战"
            ]
        """.trimIndent()

        assertEquals(
            listOf("量子计算最新进展", "quantum computing hardware roadmap", "量子纠错的主要挑战"),
            parseResearchSubQueries(raw, fallbackTopic = "量子计算"),
        )
    }

    @Test
    fun parseResearchSubQueriesReadsJsonObjectArray() {
        val raw = JSONArray()
            .put(JSONObject().put("query", "检索一"))
            .put(JSONObject().put("q", "检索二"))
            .put(JSONObject().put("text", "检索三"))
            .toString()

        assertEquals(
            listOf("检索一", "检索二", "检索三"),
            parseResearchSubQueries(raw, fallbackTopic = "主题", maxQueries = 4),
        )
    }

    @Test
    fun parseResearchSubQueriesReadsNumberedListAndStripsMarkers() {
        val raw = """
            1. 背景与定义
            2、关键技术
            3) 主要风险
            4）未来趋势
        """.trimIndent()

        assertEquals(
            listOf("背景与定义", "关键技术", "主要风险", "未来趋势"),
            parseResearchSubQueries(raw, fallbackTopic = "主题"),
        )
    }

    @Test
    fun parseResearchSubQueriesReadsBulletList() {
        val raw = """
            - 第一项
            * 第二项
            • 第三项
        """.trimIndent()

        assertEquals(
            listOf("第一项", "第二项", "第三项"),
            parseResearchSubQueries(raw, fallbackTopic = "主题"),
        )
    }

    @Test
    fun parseResearchSubQueriesFallsBackForEmptyOrUnparseableText() {
        assertEquals(listOf("默认主题"), parseResearchSubQueries("", "默认主题"))
        assertEquals(listOf("默认主题"), parseResearchSubQueries("   \n  ", "默认主题"))
        assertEquals(listOf("默认主题"), parseResearchSubQueries("没有列表也没有 JSON", "默认主题"))
        assertEquals(emptyList<String>(), parseResearchSubQueries("1. 一", "主题", maxQueries = 0))
    }

    @Test
    fun parseResearchSubQueriesDeduplicatesAndTruncates() {
        val raw = """
            1. 重复问题
            2. 重复问题
            3. 另一个问题
            4. 第三个问题
            5. 第四个问题
        """.trimIndent()

        assertEquals(
            listOf("重复问题", "另一个问题"),
            parseResearchSubQueries(raw, fallbackTopic = "主题", maxQueries = 2),
        )
    }

    @Test
    fun parseResearchSubQueriesNormalizesQuotesAndWhitespace() {
        val raw = """["  \"引号问题\"  ", "**粗体问题**"]"""

        assertEquals(
            listOf("引号问题", "粗体问题"),
            parseResearchSubQueries(raw, fallbackTopic = "主题"),
        )
    }

    @Test
    fun extractUrlsReadsTitlesUrlsAndSnippets() {
        val raw = JSONObject()
            .put("ok", true)
            .put("tool", "web_search")
            .put(
                "results",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", 1)
                            .put("title", "来源一")
                            .put("url", "https://example.com/a")
                            .put("snippet", "摘要一"),
                    )
                    .put(
                        JSONObject()
                            .put("id", 2)
                            .put("title", "来源二")
                            .put("url", "https://example.com/b")
                            .put("summary", "摘要二"),
                    ),
            )
            .toString()

        val sources = extractUrlsFromSearchToolResult(raw)

        assertEquals(2, sources.size)
        assertEquals(1, sources[0].index)
        assertEquals("来源一", sources[0].title)
        assertEquals("https://example.com/a", sources[0].url)
        assertEquals("摘要一", sources[0].snippet)
        assertEquals(0, sources[0].fetchedChars)
        assertEquals(2, sources[1].index)
        assertEquals("摘要二", sources[1].snippet)
    }

    @Test
    fun extractUrlsSkipsInvalidEntriesAndDeduplicates() {
        val raw = JSONArray()
            .put(JSONObject().put("title", "缺失 URL"))
            .put(JSONObject().put("title", "脚本").put("url", "javascript:alert(1)"))
            .put(JSONObject().put("title", "有效").put("url", "https://example.com/x"))
            .put(JSONObject().put("title", "重复").put("url", "https://example.com/x"))
            .put(JSONObject().put("title", "第二个").put("url", "https://example.com/y"))
            .toString()

        val sources = extractUrlsFromSearchToolResult(raw, maxUrls = 6)

        assertEquals(2, sources.size)
        assertEquals(listOf("https://example.com/x", "https://example.com/y"), sources.map { it.url })
        assertEquals(listOf(1, 2), sources.map { it.index })
    }

    @Test
    fun extractUrlsRespectsLimitAndToleratesMalformedJson() {
        val raw = JSONObject()
            .put("ok", true)
            .put(
                "results",
                JSONArray()
                    .put(JSONObject().put("title", "一").put("url", "https://example.com/1"))
                    .put(JSONObject().put("title", "二").put("url", "https://example.com/2"))
                    .put(JSONObject().put("title", "三").put("url", "https://example.com/3")),
            )
            .toString()

        assertEquals(2, extractUrlsFromSearchToolResult(raw, maxUrls = 2).size)
        assertTrue(extractUrlsFromSearchToolResult("not json at all").isEmpty())
        assertTrue(extractUrlsFromSearchToolResult("{\"ok\":false}").isEmpty())
        assertTrue(extractUrlsFromSearchToolResult(raw, maxUrls = 0).isEmpty())
    }

    @Test
    fun extractUrlsReadsNestedContentJson() {
        val inner = JSONArray()
            .put(JSONObject().put("title", "内层来源").put("url", "https://example.com/nested").put("snippet", "内层摘要"))
            .toString()
        val raw = JSONObject()
            .put("ok", true)
            .put("content", inner)
            .toString()

        val sources = extractUrlsFromSearchToolResult(raw)

        assertEquals(1, sources.size)
        assertEquals("内层来源", sources[0].title)
        assertEquals("https://example.com/nested", sources[0].url)
    }

    @Test
    fun extractUrlsSupportsDataWrapperAndTitleFallback() {
        val raw = JSONObject()
            .put("ok", true)
            .put(
                "data",
                JSONObject().put(
                    "results",
                    JSONArray().put(JSONObject().put("url", "https://example.com/untitled")),
                ),
            )
            .toString()

        val sources = extractUrlsFromSearchToolResult(raw)

        assertEquals(1, sources.size)
        assertEquals("https://example.com/untitled", sources[0].title)
    }
}
